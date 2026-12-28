package alanna.compose.testutils

import alanna.compose.parser.material3.Material3Defaults

/**
 * Material 3 default values for tests that do not depend on the version: the values Alanna uses
 * when no version is found (1.4). A test of a version-specific value gets its own set with
 * [Material3Defaults.forVersion].
 */
val TEST_MATERIAL3: Material3Defaults = Material3Defaults.forVersion(null)
