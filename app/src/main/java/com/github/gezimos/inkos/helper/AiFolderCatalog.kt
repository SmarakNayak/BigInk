package com.github.gezimos.inkos.helper

/**
 * Pure resolution logic for the Home Dock's Robot AI folder.
 *
 * When the user has not explicitly customized [customPackages] (empty set), the folder
 * automatically displays whichever of the curated default AI apps (ChatGPT, Gemini, Claude)
 * are installed—so installing Claude later makes it appear immediately with zero setup.
 * Once the user edits the folder, [customPackages] becomes the exact ordered/filtered set.
 */
object AiFolderCatalog {

    data class AiAppItem(
        val packageName: String,
        val label: String,
    )

    val DEFAULT_AI_PACKAGES: List<String> = listOf(
        "com.openai.chatgpt",       // ChatGPT
        "com.google.android.apps.bard", // Gemini
        "com.anthropic.claude",     // Claude
    )

    private val DEFAULT_ORDER: Map<String, Int> =
        DEFAULT_AI_PACKAGES.withIndex().associate { (index, pkg) -> pkg to index }

    /**
     * Resolves the ordered list of apps to show inside the AI folder given [installedApps]
     * (packageName -> display label) and the optional [customPackages] override from Prefs.
     */
    fun resolveEntries(
        installedApps: Map<String, String>,
        customPackages: Set<String>
    ): List<AiAppItem> {
        val targetPackages: List<String> = if (customPackages.isEmpty()) {
            DEFAULT_AI_PACKAGES.filter { it in installedApps }
        } else {
            customPackages
                .filter { it in installedApps }
                .sortedWith(
                    compareBy<String>(
                        { DEFAULT_ORDER[it] ?: Int.MAX_VALUE },
                        { installedApps[it]?.lowercase() ?: it.lowercase() }
                    )
                )
        }
        return targetPackages.map { pkg ->
            AiAppItem(packageName = pkg, label = installedApps[pkg] ?: pkg)
        }
    }

    /**
     * Initial selection when opening the "Edit AI Folder" picker: if the user hasn't customized
     * the set yet, pre-select whichever default AI apps are currently installed.
     */
    fun initialSelectionForEditor(
        installedPackages: Set<String>,
        customPackages: Set<String>
    ): Set<String> = if (customPackages.isEmpty()) {
        DEFAULT_AI_PACKAGES.filter { it in installedPackages }.toSet()
    } else {
        customPackages.intersect(installedPackages)
    }
}
