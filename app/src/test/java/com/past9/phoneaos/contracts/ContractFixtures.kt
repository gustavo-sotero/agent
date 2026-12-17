package com.past9.phoneaos.contracts

import org.json.JSONObject
import java.io.File

/** Loads the versioned JSON fixtures shared with `server-personal/`. */
object ContractFixtures {
    val dir: File by lazy {
        val p = System.getProperty("contractsDir")?.trim().orEmpty()
        when {
            p.isNotEmpty() -> File(p)
            File("../contracts/fixtures").isDirectory -> File("../contracts/fixtures")
            else -> File("contracts/fixtures")
        }
    }

    fun names(): List<String> = dir.listFiles { f -> f.isFile && f.name.endsWith(".json") }
        ?.map { it.name.removeSuffix(".json") }?.sorted().orEmpty()

    fun load(name: String): JSONObject = JSONObject(File(dir, "$name.json").readText(Charsets.UTF_8))
}
