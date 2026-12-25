package com.arch.browser.data

import android.content.ContentValues
import androidx.core.database.sqlite.transaction
import com.arch.browser.util.Secrets
import java.net.IDN

/** A stored login; [secret] is encrypted. */
class Login(val id: Long, val host: String, val username: String, val secret: String)

/** Not a data class: toString() must never show the password. */
class PlainLogin(val host: String, val username: String, val password: String)

/** Saved passwords. All methods block; call them off the main thread. */
class Logins(
    private val db: ArchDatabase,
    private val encrypt: (String) -> String = Secrets::encrypt,
    private val decrypt: (String) -> String? = Secrets::decrypt,
) {

    fun all(): List<Login> = query(null)

    fun forHost(host: String): List<Login> = query("host=?", host)

    fun find(host: String, username: String): Login? = query("host=? AND username=?", host, username).firstOrNull()

    /** Null if it cannot be decrypted on this phone. */
    fun password(login: Login): String? = decrypt(login.secret)

    /** Insert or replace by host and username. With [id], that row is edited and any other row in the way is replaced. */
    fun save(login: PlainLogin, id: Long = 0) {
        db.put(TABLE, 0, values(login, id))
    }

    /** All or nothing. Encrypts first, so the slow keystore does not hold the database. */
    fun saveAll(logins: List<PlainLogin>) {
        val rows = logins.map { values(it, 0) }
        db.writableDatabase.transaction { rows.forEach { db.put(TABLE, 0, it) } }
    }

    fun delete(id: Long) = db.delete(TABLE, id)

    // An edit is written as INSERT OR REPLACE with its own _id: SQLite then drops both the old version and a colliding row.
    private fun values(login: PlainLogin, id: Long) = ContentValues().apply {
        if (id > 0) put("_id", id)
        put("host", login.host)
        put("username", login.username)
        put("secret", encrypt(login.password))
    }

    private fun query(where: String?, vararg args: String): List<Login> =
        db.readableDatabase.query(
            TABLE, arrayOf("_id", "host", "username", "secret"), where, args, null, null,
            "host COLLATE NOCASE,username COLLATE NOCASE,_id",
        ).use { c ->
            buildList { while (c.moveToNext()) add(Login(c.getLong(0), c.getString(1), c.getString(2), c.getString(3))) }
        }

    companion object {
        private const val TABLE = "logins"

        private val HOST_PORT = Regex("(\\[[^\\]]*\\]|[^:\\[\\]]*)(?::([0-9]*))?")
        private val NAME = Regex("[a-z0-9._-]+")
        private val NUMBER = Regex("[0-9]+|0x[0-9a-f]*")
        private val OCTET = Regex("0|[1-9][0-9]{0,2}")
        private val GROUP = Regex("[0-9a-f]{1,4}")

        /**
         * The key a login is stored under: what JavaScript calls `location.host`, for https pages only.
         * Null for anything else, and whenever it is not certain that a browser would read the same host.
         */
        fun host(url: String): String? {
            if (url.take(8).lowercase() != "https://") return null
            val end = url.indexOfAny(charArrayOf('/', '?', '#', '\\'), 8)
            val authority = url.substring(8, if (end < 0) url.length else end)
            val match = HOST_PORT.matchEntire(authority.substringAfterLast('@')) ?: return null
            val (raw, digits) = match.destructured
            val port = if (digits.isEmpty()) 443 else digits.toIntOrNull() ?: return null
            if (port > 65535) return null
            val host = (if (raw.startsWith("[")) ipv6(raw.drop(1).dropLast(1).lowercase()) else name(raw)) ?: return null
            return if (port == 443) host else "$host:$port"
        }

        private fun name(raw: String): String? {
            // java.net.IDN follows the 2003 rules and turns these into another domain than browsers do.
            if (raw.any { it in "\u00DF\u1E9E\u03C2\u200C\u200D" }) return null
            val ascii = if (raw.all { it.code < 128 }) raw else runCatching { IDN.toASCII(raw) }.getOrNull() ?: return null
            val name = ascii.lowercase()
            if (!NAME.matches(name)) return null
            // Browsers read a numeric last label as IPv4 and rewrite short forms (127.1); take only the final form.
            if (NUMBER.matches(name.removeSuffix(".").substringAfterLast('.'))) {
                val octets = name.split('.')
                if (octets.size != 4 || !octets.all { OCTET.matches(it) && it.toInt() < 256 }) return null
            }
            return name
        }

        /** Browser spelling: no leading zeros, the first longest run of zeros as "::". Embedded IPv4 is not supported. */
        private fun ipv6(text: String): String? {
            val halves = text.split("::")
            if (halves.size > 2) return null
            val parts = halves.map { if (it.isEmpty()) emptyList() else it.split(':') }
            val gap = 8 - parts.sumOf { it.size }
            if (if (parts.size == 2) gap < 1 else gap != 0) return null
            val all = parts.first() + List(gap) { "0" } + parts.drop(1).flatten()
            if (!all.all { GROUP.matches(it) }) return null
            val groups = all.map { it.trimStart('0').ifEmpty { "0" } }
            for (run in 8 downTo 2) for (at in 0..8 - run) {
                if (groups.subList(at, at + run).all { it == "0" }) {
                    return "[${groups.take(at).joinToString(":")}::${groups.drop(at + run).joinToString(":")}]"
                }
            }
            return groups.joinToString(":", "[", "]")
        }
    }
}
