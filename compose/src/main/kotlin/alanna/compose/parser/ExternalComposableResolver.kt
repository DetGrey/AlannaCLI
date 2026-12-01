package alanna.compose.parser

import alanna.compose.psi.KotlinFileParser
import alanna.compose.psi.KotlinSyntaxException
import alanna.compose.psi.ParsedKotlinFile
import alanna.compose.psi.TargetComposableResolver
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtImportDirective
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtObjectDeclaration
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import kotlin.io.path.extension
import kotlin.io.path.isRegularFile

/**
 * Resolved external `@Composable` function together with its declaring file and intra-file lookup map.
 *
 * @property parsedFile The parsed Kotlin source file declaring [function].
 * @property function The resolved `@Composable` function declaration.
 * @property intraFileComposables Non-preview top-level composables declared in [parsedFile],
 *                                allowing local helper expansion inside the external file.
 */
data class ExternalComposableResolution(
    val parsedFile: ParsedKotlinFile,
    val function: KtNamedFunction,
    val intraFileComposables: Map<String, KtNamedFunction>
)

/**
 * Syntactically resolves project-internal `@Composable` declarations across Kotlin files
 * without compiler symbol resolution (FR-12, A.22).
 *
 * Resolution follows a lazy, bounded lookup order:
 * 1. Explicit imports (including `as` aliases), filtering out standard library and 3rd-party prefixes in O(1).
 * 2. Wildcard imports (`import pkg.*`) for project-internal packages.
 * 3. Intra-package sibling files in the calling file's directory.
 *
 * For each candidate package directory, an exact `<Name>.kt` match is attempted first in O(1),
 * falling back to a single-directory (non-recursive) scan for multi-component files
 * (e.g. `Badges.kt` declaring `ScoreBadge` and `StatusBadge`) and `object`-scoped composables
 * (e.g. `Skeletons.SectionDetail`).
 *
 * @property fileParser Reusable syntactic PSI parser.
 */
class ExternalComposableResolver(
    private val fileParser: KotlinFileParser,
    private val enableCache: Boolean = false
) {

    private val sharedSourceRootsCache: ConcurrentHashMap<Pair<Path, String>, List<Path>>? =
        if (enableCache) ConcurrentHashMap() else null
    private val sharedPackageDirsCache: ConcurrentHashMap<Pair<List<Path>, String>, List<Path>>? =
        if (enableCache) ConcurrentHashMap() else null

    /**
     * Opens a stateful lookup session scoped to a single AST transformation run.
     *
     * The session caches parsed files, failed parse attempts, and package directory scans
     * in memory so each external file or directory is read at most once per transformation.
     *
     * @param projectRoot Optional explicit project root; inferred from file ancestry when omitted.
     * @return A fresh [ExternalComposableLookupSession] instance.
     */
    fun openSession(projectRoot: Path? = null): ExternalComposableLookupSession =
        ExternalComposableLookupSession(
            fileParser = fileParser,
            projectRoot = projectRoot,
            sharedSourceRootsCache = if (projectRoot == null) sharedSourceRootsCache else null,
            sharedPackageDirsCache = sharedPackageDirsCache
        )

    companion object {
        internal val IGNORED_IMPORT_PREFIXES: List<String> = listOf(
            "androidx.",
            "android.",
            "kotlin.",
            "kotlinx.",
            "java.",
            "javax.",
            "com.google."
        )

        /**
         * Returns true when [importPath] belongs to a known standard library or 3rd-party package
         * that should be skipped without touching the filesystem.
         */
        internal fun isIgnoredImportPrefix(importPath: String): Boolean =
            IGNORED_IMPORT_PREFIXES.any { importPath.startsWith(it) }
    }
}

/**
 * Per-transformation stateful session for lazy multi-file composable resolution (FR-12).
 *
 * Maintains in-memory caches for parsed files, resolution results, source roots, and
 * non-recursive package directory scans to eliminate redundant disk I/O and PSI re-parsing.
 */
class ExternalComposableLookupSession(
    private val fileParser: KotlinFileParser,
    private val projectRoot: Path? = null,
    private val sharedSourceRootsCache: ConcurrentHashMap<Pair<Path, String>, List<Path>>? = null,
    private val sharedPackageDirsCache: ConcurrentHashMap<Pair<List<Path>, String>, List<Path>>? = null
) {

    private val parsedFileCache: MutableMap<Path, ParsedKotlinFile?> = HashMap()
    private val kotlinDirFilesCache: MutableMap<Path, List<KotlinFileEntry>> = HashMap()
    private val resolutionCache: MutableMap<ResolutionCacheKey, ExternalComposableResolution?> = HashMap()
    private val modifierExtensions: MutableMap<Pair<Path, String>, KtNamedFunction?> = HashMap()

    private val packageDirsCache: MutableMap<Pair<List<Path>, String>, List<Path>> =
        sharedPackageDirsCache ?: HashMap()
    private val sourceRootsCache: MutableMap<Pair<Path, String>, List<Path>> =
        sharedSourceRootsCache ?: HashMap()

    /**
     * Resolves an external `@Composable` called as [calleeName] (or `[receiverName].[calleeName]`
     * for object-scoped composables) from within [callingFile].
     *
     * @param calleeName Simple function name at the call site (e.g. `CoverImage` or `SectionDetail`).
     * @param callingFile Parsed Kotlin file containing the call site.
     * @param receiverName Optional object receiver name for qualified calls (e.g. `Skeletons`).
     * @param namedArguments Optional argument names provided at the call site to disambiguate overloads.
     * @return Resolved [ExternalComposableResolution], or null if unresolved, 3rd-party, or unparseable.
     */
    fun resolve(
        calleeName: String,
        callingFile: ParsedKotlinFile,
        receiverName: String? = null,
        namedArguments: Set<String> = emptySet()
    ): ExternalComposableResolution? {
        if (calleeName.isBlank()) return null

        val cacheKey = ResolutionCacheKey(
            callingFilePath = callingFile.filePath.toAbsolutePath().normalize(),
            receiverName = receiverName,
            calleeName = calleeName,
            namedArguments = namedArguments
        )
        if (resolutionCache.containsKey(cacheKey)) {
            return resolutionCache[cacheKey]
        }

        val target = buildLookupTarget(calleeName, receiverName, namedArguments)
        val resolved = if (target != null) resolveTarget(target, callingFile) else null

        resolutionCache[cacheKey] = resolved
        return resolved
    }

    /** Resolves a unique top-level Modifier extension in the caller's package. */
    internal fun resolveModifierExtension(name: String, callingFile: ParsedKotlinFile): KtNamedFunction? {
        val caller = callingFile.filePath.toAbsolutePath().normalize()
        val key = caller to name
        if (modifierExtensions.containsKey(key)) return modifierExtensions[key]
        val resolved = findModifierExtension(name, caller, callingFile.ktFile)
        modifierExtensions[key] = resolved
        return resolved
    }

    /** Searches the calling file and its direct Kotlin siblings without guessing between overloads. */
    private fun findModifierExtension(name: String, caller: Path, file: KtFile): KtNamedFunction? {
        if (findExplicitImport(file, name) != null) return null
        val directory = caller.parent ?: return null
        val candidates = readKotlinDirectoryFiles(directory).asSequence()
            .filter { it.path != caller && it.lines.any { line -> line.contains(name) } }
            .mapNotNull { parseFileSafely(it.path)?.ktFile }
            .filter { it.packageFqName == file.packageFqName }
        return (sequenceOf(file) + candidates).flatMap { candidate ->
            candidate.declarations.asSequence().filterIsInstance<KtNamedFunction>().filter { function ->
                function.name == name && function.receiverTypeReference != null &&
                    (candidate === file || !isPrivateDeclaration(function))
            }
        }.take(2).toList().singleOrNull()
    }

    /**
     * Creates a polymorphic [LookupTarget] for either a top-level composable call or
     * a dot-qualified `Object.Composable` call, or returns null for non-PascalCase symbols.
     */
    private fun buildLookupTarget(
        calleeName: String,
        receiverName: String?,
        namedArguments: Set<String>
    ): LookupTarget? {
        if (receiverName != null) {
            if (receiverName.isBlank() || !receiverName.first().isUpperCase()) return null
            return ObjectMemberTarget(
                importedSymbolName = receiverName,
                memberName = calleeName,
                namedArguments = namedArguments
            )
        }
        if (!calleeName.first().isUpperCase()) return null
        return TopLevelFunctionTarget(
            importedSymbolName = calleeName,
            namedArguments = namedArguments
        )
    }

    /**
     * Resolves [target] using a unified 3-step lookup:
     * 1. Explicit import (including `as` aliases).
     * 2. Project-internal wildcard imports (`import pkg.*`).
     * 3. Intra-package sibling files in the calling file's directory.
     */
    private fun resolveTarget(
        target: LookupTarget,
        callingFile: ParsedKotlinFile
    ): ExternalComposableResolution? {
        if (target.checkCallingFileFirst) {
            val sameFileMatch = target.findInFile(
                parsedFile = callingFile,
                resolvedSymbolName = target.importedSymbolName,
                allowPrivate = true
            )
            if (sameFileMatch != null) return sameFileMatch
        }

        val sourceRoots = resolveSourceRoots(callingFile)

        // Step 1: Explicit import match (including `import pkg.Orig as Alias` and `import pkg.Obj.Composable`)
        val explicitImport = findExplicitImport(callingFile.ktFile, target.importedSymbolName)
        if (explicitImport != null) {
            val importPath = explicitImport.importPath ?: return null
            val fqName = importPath.fqName.asString()
            if (ExternalComposableResolver.isIgnoredImportPrefix(fqName)) return null

            val resolvedSymbolName = importPath.fqName.shortName().asString()
            val parentFqName = importPath.fqName.parent()
            val directMatch = resolveInPackage(
                packageName = parentFqName.asString(),
                symbolName = resolvedSymbolName,
                target = target,
                sourceRoots = sourceRoots,
                callingFilePath = callingFile.filePath
            )
            if (directMatch != null || target !is TopLevelFunctionTarget || parentFqName.isRoot) {
                return directMatch
            }

            // Fallback: resolve `import pkg.Object.Composable` by targeting the enclosing object member (RC-17).
            val ownerObjectName = parentFqName.shortName().asString()
            if (ownerObjectName.firstOrNull()?.isUpperCase() == true && !parentFqName.parent().isRoot) {
                return resolveInPackage(
                    packageName = parentFqName.parent().asString(),
                    symbolName = ownerObjectName,
                    target = ObjectMemberTarget(
                        importedSymbolName = ownerObjectName,
                        memberName = resolvedSymbolName,
                        namedArguments = target.namedArguments
                    ),
                    sourceRoots = sourceRoots,
                    callingFilePath = callingFile.filePath
                )
            }
            return null
        }

        // Step 2: Wildcard imports (`import com.example.ui.components.*`)
        val wildCardPackages = extractProjectWildcardPackages(callingFile.ktFile)
        for (packageName in wildCardPackages) {
            val resolved = resolveInPackage(
                packageName = packageName,
                symbolName = target.importedSymbolName,
                target = target,
                sourceRoots = sourceRoots,
                callingFilePath = callingFile.filePath
            )
            if (resolved != null) return resolved
        }

        // Step 3: Intra-package sibling lookup in the same directory
        val parentDir = callingFile.filePath.parent ?: return null
        return resolveInDirectory(
            directory = parentDir,
            symbolName = target.importedSymbolName,
            target = target,
            callingFilePath = callingFile.filePath,
            expectedPackage = callingFile.ktFile.packageFqName.asString()
        )
    }

    /**
     * Resolves [target] for [symbolName] across existing directories matching [packageName] under [sourceRoots].
     */
    private fun resolveInPackage(
        packageName: String,
        symbolName: String,
        target: LookupTarget,
        sourceRoots: List<Path>,
        callingFilePath: Path
    ): ExternalComposableResolution? {
        val packageDirs = findExistingPackageDirs(sourceRoots, packageName)
        for (dir in packageDirs) {
            val resolved = resolveInDirectory(
                directory = dir,
                symbolName = symbolName,
                target = target,
                callingFilePath = callingFilePath,
                expectedPackage = packageName
            )
            if (resolved != null) return resolved
        }
        return null
    }

    /**
     * Resolves [target] for [symbolName] inside a single [directory].
     * Probes `<symbolName>.kt` in O(1) first, then falls back to non-recursive candidate scanning.
     */
    private fun resolveInDirectory(
        directory: Path,
        symbolName: String,
        target: LookupTarget,
        callingFilePath: Path,
        expectedPackage: String
    ): ExternalComposableResolution? {
        if (!Files.isDirectory(directory)) return null
        val normalizedCaller = callingFilePath.toAbsolutePath().normalize()

        // Fast O(1) path: exact 1:1 filename match (<SymbolName>.kt)
        val exactPath = directory.resolve("$symbolName.kt").toAbsolutePath().normalize()
        if (exactPath != normalizedCaller && Files.isRegularFile(exactPath)) {
            val match = resolveInCandidateFile(exactPath, expectedPackage, symbolName, target)
            if (match != null) return match
        }

        // Non-recursive fallback: check other @Composable .kt files in the same package directory
        val candidatePaths = findCandidateFiles(directory, target.declarationKeyword, symbolName)
        for (candidatePath in candidatePaths) {
            if (candidatePath == normalizedCaller || candidatePath == exactPath) continue
            val match = resolveInCandidateFile(candidatePath, expectedPackage, symbolName, target)
            if (match != null) return match
        }
        return null
    }

    /**
     * Safely parses [candidatePath], verifies package alignment, and delegates symbol matching to [target].
     */
    private fun resolveInCandidateFile(
        candidatePath: Path,
        expectedPackage: String,
        symbolName: String,
        target: LookupTarget
    ): ExternalComposableResolution? {
        val parsed = parseFileSafely(candidatePath) ?: return null
        if (!matchesPackage(parsed.ktFile, expectedPackage)) return null
        return target.findInFile(parsedFile = parsed, resolvedSymbolName = symbolName, allowPrivate = false)
    }

    /**
     * Finds a non-private, non-preview top-level `@Composable` function named [functionName] in [parsedFile].
     */
    private fun findTopLevelComposableInFile(
        parsedFile: ParsedKotlinFile,
        functionName: String,
        namedArguments: Set<String>
    ): ExternalComposableResolution? {
        val candidates = parsedFile.ktFile.declarations
            .filterIsInstance<KtNamedFunction>()
            .filter { fn ->
                fn.name == functionName &&
                    !isPrivateDeclaration(fn) &&
                    TargetComposableResolver.isComposable(fn) &&
                    !TargetComposableResolver.isPreview(fn)
            }
        val selected = selectBestOverload(candidates, namedArguments) ?: return null
        return ExternalComposableResolution(
            parsedFile = parsedFile,
            function = selected,
            intraFileComposables = TargetComposableResolver.extractIntraFileComposables(parsedFile.ktFile)
        )
    }

    /**
     * Finds a `@Composable` member function named [memberName] inside `object [objectName]` in [parsedFile].
     */
    private fun findObjectComposableInFile(
        parsedFile: ParsedKotlinFile,
        objectName: String,
        memberName: String,
        allowPrivate: Boolean,
        namedArguments: Set<String>
    ): ExternalComposableResolution? {
        val targetObject = parsedFile.ktFile.declarations
            .filterIsInstance<KtObjectDeclaration>()
            .firstOrNull { obj ->
                obj.name == objectName && (allowPrivate || !isPrivateDeclaration(obj))
            } ?: return null

        val candidates = targetObject.declarations
            .filterIsInstance<KtNamedFunction>()
            .filter { fn ->
                fn.name == memberName &&
                    (allowPrivate || !isPrivateDeclaration(fn)) &&
                    TargetComposableResolver.isComposable(fn) &&
                    !TargetComposableResolver.isPreview(fn)
            }
        val selected = selectBestOverload(candidates, namedArguments) ?: return null
        return ExternalComposableResolution(
            parsedFile = parsedFile,
            function = selected,
            intraFileComposables = TargetComposableResolver.extractIntraFileComposables(parsedFile.ktFile)
        )
    }

    /**
     * Disambiguates overloaded composables by preferring the candidate whose parameter list
     * covers the highest number of named arguments passed at the call site.
     */
    private fun selectBestOverload(
        candidates: List<KtNamedFunction>,
        namedArguments: Set<String>
    ): KtNamedFunction? {
        if (candidates.size <= 1 || namedArguments.isEmpty()) {
            return candidates.firstOrNull()
        }
        return candidates.maxByOrNull { fn ->
            val paramNames = fn.valueParameters.mapNotNullTo(HashSet()) { it.name }
            namedArguments.count { it in paramNames }
        }
    }

    /**
     * Parses [filePath] once per session, catching syntax and I/O failures as safe fallbacks (A.22 §2.2).
     */
    private fun parseFileSafely(filePath: Path): ParsedKotlinFile? {
        val normalized = filePath.toAbsolutePath().normalize()
        if (parsedFileCache.containsKey(normalized)) {
            return parsedFileCache[normalized]
        }

        val parsed = try {
            fileParser.parseFile(normalized)
        } catch (_: KotlinSyntaxException) {
            null
        } catch (_: IOException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
        parsedFileCache[normalized] = parsed
        return parsed
    }

    /**
     * Resolves and caches candidate source roots for [callingFile] to avoid repeated root inference.
     */
    private fun resolveSourceRoots(callingFile: ParsedKotlinFile): List<Path> {
        val normalizedPath = callingFile.filePath.toAbsolutePath().normalize()
        val packageName = callingFile.ktFile.packageFqName.asString()
        return sourceRootsCache.getOrPut(normalizedPath to packageName) {
            ProjectSourceLocator.collectCandidateSourceRoots(
                filePath = normalizedPath,
                packageName = packageName,
                projectRoot = projectRoot
            )
        }
    }

    /**
     * Filters cached `@Composable` `.kt` files directly inside [directory] to those containing a
     * line with both [declarationKeyword] (`"fun "` or `"object "`) and [symbolName], avoiding
     * call-site false parses while keeping full declaration verification strictly in PSI.
     */
    private fun findCandidateFiles(
        directory: Path,
        declarationKeyword: String,
        symbolName: String
    ): List<Path> =
        readKotlinDirectoryFiles(directory).mapNotNull { entry ->
            if (!entry.containsComposable) return@mapNotNull null
            val matchesLine = entry.lines.any { line ->
                line.contains(declarationKeyword) && line.contains(symbolName)
            }
            if (matchesLine) entry.path else null
        }

    /**
     * Reads and caches all `.kt` files directly inside [directory].
     * Performs a single non-recursive directory listing per directory per lookup session.
     */
    private fun readKotlinDirectoryFiles(directory: Path): List<KotlinFileEntry> {
        val normalizedDir = directory.toAbsolutePath().normalize()
        val cached = kotlinDirFilesCache[normalizedDir]
        if (cached != null) return cached

        val entries = mutableListOf<KotlinFileEntry>()
        try {
            Files.list(normalizedDir).use { stream ->
                val kotlinFiles = stream.filter { it.isRegularFile() && it.extension.equals("kt", ignoreCase = true) }
                    .toList()
                for (file in kotlinFiles) {
                    val normalizedFile = file.toAbsolutePath().normalize()
                    val text = readFileTextSafely(normalizedFile) ?: continue
                    entries.add(KotlinFileEntry(normalizedFile, text.lines(), text.contains("@Composable")))
                }
            }
        } catch (_: IOException) {
            // Safe fallback when directory cannot be listed
        }

        kotlinDirFilesCache[normalizedDir] = entries
        return entries
    }

    private fun readFileTextSafely(filePath: Path): String? = try {
        Files.readString(filePath, StandardCharsets.UTF_8)
    } catch (_: IOException) {
        null
    }

    private fun findExplicitImport(ktFile: KtFile, localName: String): KtImportDirective? =
        ktFile.importDirectives.firstOrNull { directive ->
            val importPath = directive.importPath ?: return@firstOrNull false
            if (importPath.isAllUnder) return@firstOrNull false
            val importedName = directive.aliasName ?: importPath.fqName.shortName().asString()
            importedName == localName
        }

    private fun extractProjectWildcardPackages(ktFile: KtFile): List<String> =
        ktFile.importDirectives.mapNotNull { directive ->
            val importPath = directive.importPath ?: return@mapNotNull null
            if (!importPath.isAllUnder) return@mapNotNull null
            val packageName = importPath.fqName.asString()
            if (ExternalComposableResolver.isIgnoredImportPrefix("$packageName.")) return@mapNotNull null
            packageName
        }

    private fun findExistingPackageDirs(sourceRoots: List<Path>, packageName: String): List<Path> {
        val key = sourceRoots to packageName
        packageDirsCache[key]?.let { return it }

        val relativeDir = if (packageName.isBlank()) "" else ProjectSourceLocator.toRelativePath(packageName)
        val dirs = sourceRoots.mapNotNull { root ->
            val dir = if (relativeDir.isEmpty()) root else root.resolve(relativeDir)
            if (Files.isDirectory(dir)) dir.toAbsolutePath().normalize() else null
        }.distinct()

        // Avoid caching empty results across watch cycles in case the package directory is created later.
        if (dirs.isNotEmpty() || sharedPackageDirsCache == null) {
            packageDirsCache[key] = dirs
        }
        return dirs
    }

    private fun matchesPackage(ktFile: KtFile, expectedPackage: String): Boolean {
        val actualPackage = ktFile.packageFqName.asString()
        return expectedPackage.isBlank() || actualPackage == expectedPackage
    }

    private fun isPrivateDeclaration(declaration: KtDeclaration): Boolean =
        declaration.hasModifier(KtTokens.PRIVATE_KEYWORD)

    /**
     * Polymorphic target encapsulating the lookup differences between top-level functions
     * and `object`-scoped composable members.
     */
    private sealed interface LookupTarget {
        val importedSymbolName: String
        val declarationKeyword: String
        val checkCallingFileFirst: Boolean
        val namedArguments: Set<String>

        fun findInFile(
            parsedFile: ParsedKotlinFile,
            resolvedSymbolName: String,
            allowPrivate: Boolean
        ): ExternalComposableResolution?
    }

    private inner class TopLevelFunctionTarget(
        override val importedSymbolName: String,
        override val namedArguments: Set<String>
    ) : LookupTarget {
        override val declarationKeyword: String = "fun "
        override val checkCallingFileFirst: Boolean = false

        override fun findInFile(
            parsedFile: ParsedKotlinFile,
            resolvedSymbolName: String,
            allowPrivate: Boolean
        ): ExternalComposableResolution? =
            findTopLevelComposableInFile(parsedFile, resolvedSymbolName, namedArguments)
    }

    private inner class ObjectMemberTarget(
        override val importedSymbolName: String,
        override val namedArguments: Set<String>,
        private val memberName: String
    ) : LookupTarget {
        override val declarationKeyword: String = "object "
        override val checkCallingFileFirst: Boolean = true

        override fun findInFile(
            parsedFile: ParsedKotlinFile,
            resolvedSymbolName: String,
            allowPrivate: Boolean
        ): ExternalComposableResolution? =
            findObjectComposableInFile(
                parsedFile = parsedFile,
                objectName = resolvedSymbolName,
                memberName = memberName,
                allowPrivate = allowPrivate,
                namedArguments = namedArguments
            )
    }

    private data class ResolutionCacheKey(
        val callingFilePath: Path,
        val receiverName: String?,
        val calleeName: String,
        val namedArguments: Set<String>
    )

    private data class KotlinFileEntry(
        val path: Path,
        val lines: List<String>,
        val containsComposable: Boolean
    )
}
