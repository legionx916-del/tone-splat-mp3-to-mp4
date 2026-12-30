package com.tonesplat.studio.engine

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

data class LoadedProject(val project: StudioProject, val assets: Map<String, ByteArray>)

/**
 * Portable .tsplat bundle: a ZIP with studio-project.v1.json and the exact asset refs it names.
 * Shared with the web studio; no platform-only fields.
 */
object ProjectBundle {
    const val PROJECT_ENTRY = "studio-project.v1.json"
    private const val MAX_ASSET_BYTES = 512 * 1024 * 1024

    private fun safeRef(ref: String): String {
        require(ref.isNotBlank()) { "Asset ref is blank" }
        require(!ref.startsWith("/") && !ref.contains("\\") && !ref.split("/").contains("..")) { "Unsafe asset ref: $ref" }
        return ref
    }

    fun write(project: StudioProject, assets: Map<String, ByteArray>, out: OutputStream) {
        validateProject(project).let { require(it.ok) { "Invalid project: ${it.errors.joinToString("; ")}" } }
        val required = buildSet {
            add(project.sourceArtworkRef)
            add(project.audioSidecarRef)
            add(project.derivedAssets.heightMapRef)
            add(project.derivedAssets.normalMapRef)
            add(project.derivedAssets.pinMaskRef)
            project.cameraSnapshotRef?.let { add(it) }
        }
        for (ref in required) require(assets.containsKey(ref)) { "Bundle is missing required asset: $ref" }
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry(PROJECT_ENTRY))
            zip.write(project.toJson().toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            for ((ref, bytes) in assets) {
                val safe = safeRef(ref)
                zip.putNextEntry(ZipEntry(safe))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
    }

    fun read(input: InputStream): LoadedProject {
        var project: StudioProject? = null
        val assets = LinkedHashMap<String, ByteArray>()
        ZipInputStream(input).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.isDirectory) continue
                val name = safeRef(entry.name)
                val bytes = readLimited(zip)
                if (name == PROJECT_ENTRY) {
                    project = parseProjectJson(bytes.toString(Charsets.UTF_8))
                } else {
                    assets[name] = bytes
                }
            }
        }
        val p = project ?: error("Bundle has no $PROJECT_ENTRY")
        val required = buildSet {
            add(p.sourceArtworkRef); add(p.audioSidecarRef); add(p.derivedAssets.heightMapRef)
            add(p.derivedAssets.normalMapRef); add(p.derivedAssets.pinMaskRef)
            p.cameraSnapshotRef?.let { add(it) }
        }
        for (ref in required) require(assets.containsKey(ref)) { "Bundle is missing required asset: $ref" }
        return LoadedProject(p, assets)
    }

    private fun readLimited(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        var total = 0
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            require(total <= MAX_ASSET_BYTES) { "Bundle entry exceeds 512 MB limit" }
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    fun writeFile(project: StudioProject, assets: Map<String, ByteArray>, file: File) {
        file.outputStream().buffered().use { write(project, assets, it) }
    }

    fun readFile(file: File): LoadedProject = file.inputStream().buffered().use { read(it) }
}
