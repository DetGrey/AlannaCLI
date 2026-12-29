package alanna.compose.parser.values

import org.jetbrains.kotlin.psi.KtDotQualifiedExpression

/**
 * Lists the full names a written reference such as `Palette.Blue` can stand for: the name as written,
 * the name through an explicit import of `Palette` (also with an alias), the name in the file's own
 * package, and the name in each package imported with `.*`.
 *
 * @param reference Written reference, e.g. `Palette.Blue`.
 * @return Candidate full names in that order, without duplicates.
 */
internal fun qualifiedReferenceNames(reference: KtDotQualifiedExpression): List<String> {
    val name = reference.text
    val owner = name.substringBefore('.')
    val suffix = name.substringAfter('.')
    val file = reference.containingKtFile
    val imports = file.importDirectives.mapNotNull { it.importPath }
    return buildList {
        add(name)
        for (path in imports) {
            if (path.isAllUnder) continue
            val visibleName = path.alias?.asString() ?: path.fqName.shortName().asString()
            if (visibleName == owner) add("${path.fqName.asString()}.$suffix")
        }
        if (!file.packageFqName.isRoot) add("${file.packageFqName.asString()}.$name")
        imports.filter { it.isAllUnder }.forEach { add("${it.fqName.asString()}.$name") }
    }.distinct()
}
