package com.framemark.native.arch

import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Stricter than the general package ladder. A lower layer may be at the same rank
 * but still have no reason to know about commands, presentation or platform globals.
 * No historic exceptions apply to these isolated packages.
 */
class FeatureBoundaryKonsistTest {
    private val root = "com.framemark.native."

    @Test
    fun sharedContractsAndBatchPolicyStayIndependentOfTheApplication() {
        val boundaries = mapOf(
            "util/json/" to listOf("util.json."),
            "product/" to listOf("product.", "util.json."),
            "catalog/model/" to listOf("catalog.model.", "util.json."),
            "engine/contract/" to listOf("engine.contract.", "product."),
            "workflow/batch/" to listOf("workflow.batch.", "product."),
        )
        val files = Arch.productionFiles.filter { it.sourceSetName == "commonMain" }
        val imports = Arch.productionImports().groupBy { Arch.repoPath(it.path) }
        for ((folder, allowed) in boundaries) {
            val members = files.filter { it.path.replace('\\', '/').contains("/com/framemark/native/$folder") }
            assertTrue(members.isNotEmpty(), "No production sources found in $folder")
            val scopedImports = members.flatMap { imports[Arch.repoPath(it.path)].orEmpty() }
            if (folder != "util/json/") {
                assertTrue(scopedImports.isNotEmpty(), "No imports resolved for $folder")
            }
            val violations = scopedImports.mapNotNull { dependency ->
                val name = dependency.name
                if (name.startsWith("kotlin.") || allowed.any { name.startsWith(root + it) }) null
                else "${Arch.repoPath(dependency.path)} -> $name"
            }
            assertTrue(violations.isEmpty(), "Feature dependencies in $folder\n" + violations.joinToString("\n"))
        }
    }

    @Test
    fun platformAdaptersNeverDependOnScreenImplementations() {
        val violations = Arch.productionImports().filter {
            val from = Arch.moduleOfPath(it.path)
            val to = Arch.moduleOfImport(it.name)
            from in setOf("engine", "userlogo", "workflow", "product", "catalog") && to.startsWith("shell")
        }
        assertTrue(violations.isEmpty(), violations.joinToString("\n") { "${it.path} -> ${it.name}" })
    }
}
