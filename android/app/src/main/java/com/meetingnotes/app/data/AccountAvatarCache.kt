package com.meetingnotes.app.data

import java.io.File
import java.security.MessageDigest

/** Owner-scoped, bounded cache for the account avatar shared by profile and Today screens. */
internal object AccountAvatarCache {
    private val ASSET_ID = Regex("[A-Za-z0-9_-]{1,100}")

    fun isValidAssetId(id: String?): Boolean = id != null && ASSET_ID.matches(id)

    fun ownerDigest(ownerScope: String): String =
        MessageDigest.getInstance("SHA-256").digest(ownerScope.toByteArray())
            .take(12).joinToString("") { "%02x".format(it) }

    fun draftFile(cacheDir: File, ownerScope: String): File =
        File(cacheDir, "account_avatar_draft_${ownerDigest(ownerScope)}.img")

    fun cachedFile(cacheDir: File, ownerScope: String, assetId: String): File? {
        if (!isValidAssetId(assetId) || ownerScope.isBlank()) return null
        return File(cacheDir, "avatar_${ownerDigest(ownerScope)}_$assetId.jpg")
    }

    fun readCached(cacheDir: File, ownerScope: String, assetId: String): ByteArray? {
        val file = cachedFile(cacheDir, ownerScope, assetId) ?: return null
        return runCatching {
            file.takeIf { it.isFile && it.length() in 1..AccountProfileTransport.MAX_IMAGE_BYTES }
                ?.readBytes()
        }.getOrNull()
    }

    fun writeCached(cacheDir: File, ownerScope: String, assetId: String, bytes: ByteArray): File? {
        if (bytes.isEmpty() || bytes.size > AccountProfileTransport.MAX_IMAGE_BYTES) return null
        val file = cachedFile(cacheDir, ownerScope, assetId) ?: return null
        return runCatching {
            cacheDir.mkdirs()
            val temp = File(cacheDir, "${file.name}.tmp")
            temp.writeBytes(bytes)
            if (!temp.renameTo(file)) {
                file.writeBytes(bytes)
                temp.delete()
            }
            file
        }.getOrNull()
    }
}
