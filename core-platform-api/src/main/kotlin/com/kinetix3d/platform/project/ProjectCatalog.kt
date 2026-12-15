/*
 * Kinetix3D Studio — core-platform-api
 * Project catalog: lists `.kproj` snapshots and creates new project files.
 */

package com.kinetix3d.platform.project

import com.kinetix3d.model.ProjectFileCodec
import com.kinetix3d.model.ProjectState
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

data class ProjectSummary(
    val projectId: String,
    val displayName: String,
    val file: File,
    val modifiedMs: Long,
    val sizeBytes: Long,
)

class ProjectCatalog(
    private val directory: File,
) {
    fun list(): List<ProjectSummary> =
        directory
            .listFiles { file -> file.isFile && file.name.endsWith(".kproj") }
            ?.mapNotNull { file ->
                runCatching {
                    val state = ProjectFileCodec.decode(file.readBytes())
                    ProjectSummary(
                        projectId = state.projectId,
                        displayName = state.activeComposition().name,
                        file = file,
                        modifiedMs = file.lastModified(),
                        sizeBytes = file.length(),
                    )
                }.getOrNull()
            }?.sortedByDescending { it.modifiedMs }
            ?: emptyList()

    fun create(
        projectId: String,
        state: ProjectState,
    ): ProjectSummary {
        validateProjectId(projectId)
        directory.mkdirs()
        val file = File(directory, "$projectId.kproj")
        val tmp = File(directory, "$projectId.kproj.tmp")
        // Atomic create: write tmp + fd.sync + atomic move; clean tmp in finally.
        try {
            FileOutputStream(tmp).use { out ->
                out.write(ProjectFileCodec.encode(state))
                out.fd.sync()
            }
            publish(tmp, file)
        } finally {
            runCatching { if (tmp.exists()) tmp.delete() }
        }
        return ProjectSummary(
            projectId = projectId,
            displayName = state.activeComposition().name,
            file = file,
            modifiedMs = file.lastModified(),
            sizeBytes = file.length(),
        )
    }

    private fun publish(
        source: File,
        target: File,
    ) {
        try {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            replaceWithBackup(source, target)
        }
    }
}
