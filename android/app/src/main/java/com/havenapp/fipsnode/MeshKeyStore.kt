package com.havenapp.fipsnode

import java.io.File

/**
 * The node's mesh key, made silently on first run and kept in app-private
 * storage. It is the node's own identity on the mesh and is NEVER a Nostr
 * account key: nothing here reads or accepts one.
 *
 * A key file that exists but does not hold a valid key is an error, never a
 * reason to make a new one: a new key is a new npub, and every peer that
 * knew this node would lose it without a word.
 */
class MeshKeyStore(
    private val dir: File,
    private val generate: () -> String?,
    private val isValid: (String) -> Boolean,
) {
    private val file get() = File(dir, "mesh/nsec")

    fun exists(): Boolean = file.exists()

    @Synchronized
    fun loadOrCreate(): String {
        val f = file
        if (f.exists()) {
            val nsec = f.readText().trim()
            check(isValid(nsec)) { "the saved mesh key is damaged (${f.path}); not replacing it" }
            return nsec
        }
        val nsec = generate() ?: error("could not make a mesh key")
        check(isValid(nsec)) { "made an invalid mesh key" }
        f.parentFile?.mkdirs()
        val tmp = File(f.parentFile, "nsec.tmp")
        tmp.writeText(nsec)
        tmp.setReadable(false, false); tmp.setReadable(true, true)
        tmp.setWritable(false, false); tmp.setWritable(true, true)
        check(tmp.renameTo(f)) { "could not save the mesh key" }
        return nsec
    }

    companion object {
        fun forApp(filesDir: File) = MeshKeyStore(
            filesDir,
            generate = { FipsNative.generateNsec() },
            isValid = { FipsNative.npub(it) != null },
        )
    }
}
