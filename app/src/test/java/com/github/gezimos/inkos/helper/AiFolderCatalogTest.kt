package com.github.gezimos.inkos.helper

import org.junit.Assert.assertEquals
import org.junit.Test

class AiFolderCatalogTest {

    @Test
    fun defaultShowsInstalledCuratedAiAppsInOrder() {
        val installed = mapOf(
            "com.google.android.apps.bard" to "Gemini",
            "com.openai.chatgpt" to "ChatGPT",
            "com.whatsapp" to "WhatsApp",
        )
        val result = AiFolderCatalog.resolveEntries(installed, emptySet())
        assertEquals(
            listOf(
                AiFolderCatalog.AiAppItem("com.openai.chatgpt", "ChatGPT"),
                AiFolderCatalog.AiAppItem("com.google.android.apps.bard", "Gemini"),
            ),
            result
        )
    }

    @Test
    fun installingClaudeAutomaticallyAddsItToDefaultFolder() {
        val installed = mapOf(
            "com.anthropic.claude" to "Claude",
            "com.google.android.apps.bard" to "Gemini",
            "com.openai.chatgpt" to "ChatGPT",
        )
        val result = AiFolderCatalog.resolveEntries(installed, emptySet())
        assertEquals(
            listOf("com.openai.chatgpt", "com.google.android.apps.bard", "com.anthropic.claude"),
            result.map { it.packageName }
        )
    }

    @Test
    fun customPackagesOverrideDefaultAndKeepCuratedOrderFirst() {
        val installed = mapOf(
            "com.openai.chatgpt" to "ChatGPT",
            "com.google.android.apps.bard" to "Gemini",
            "ai.perplexity.app.android" to "Perplexity",
            "com.anthropic.claude" to "Claude",
        )
        val custom = setOf("ai.perplexity.app.android", "com.anthropic.claude")
        val result = AiFolderCatalog.resolveEntries(installed, custom)
        assertEquals(
            listOf("com.anthropic.claude", "ai.perplexity.app.android"),
            result.map { it.packageName }
        )
    }

    @Test
    fun initialSelectionPreselectsInstalledDefaultsWhenUnset() {
        val installed = setOf("com.openai.chatgpt", "com.whatsapp")
        assertEquals(
            setOf("com.openai.chatgpt"),
            AiFolderCatalog.initialSelectionForEditor(installed, emptySet())
        )
    }
}
