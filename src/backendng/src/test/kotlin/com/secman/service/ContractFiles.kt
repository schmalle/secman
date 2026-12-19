package com.secman.service

import java.nio.file.Files
import java.nio.file.Path

/** Finds the shared contract files under `docs/contracts` from whichever directory the tests run in. */
object ContractFiles {
    /** Walks up from the working directory (module or repository root) to `docs/contracts/[name]`. */
    fun locate(name: String): Path {
        var dir: Path? = Path.of(System.getProperty("user.dir")).toAbsolutePath()
        while (dir != null) {
            val candidate = dir.resolve("docs/contracts/$name")
            if (Files.isRegularFile(candidate)) return candidate
            dir = dir.parent
        }
        throw IllegalStateException("docs/contracts/$name not found above ${System.getProperty("user.dir")}")
    }
}
