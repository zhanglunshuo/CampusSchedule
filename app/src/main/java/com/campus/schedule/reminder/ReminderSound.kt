package com.campus.schedule.reminder

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 提醒音（上课提示音）模型与工具。
 *
 * id 编码约定（只用一个字符串就能还原出音频来源）：
 * - "system"                系统默认通知音：不显式给渠道设置声音，交给系统决定
 * - "ringtone::<uri>"       系统铃声库里的某条通知音（试听、设为渠道声音）
 * - "custom::<uri>"         用户导入的音频：已复制进系统「铃声」目录，uri 是 MediaStore 的 content uri
 *
 * 为什么导入的文件要进 MediaStore 而不是 app 私有目录：
 * 通知渠道的声音由 system_server 在通知时播放，它读不到 /data/data/包名/files 下的文件，
 * 所以必须放在系统能读的位置（Ringtones 目录 + MediaStore 记录），顺便还能出现在系统铃声选择器里。
 */
data class ReminderSound(val id: String, val label: String) {

    companion object {
        const val SYSTEM_ID = "system"
        const val RINGTONE_PREFIX = "ringtone::"
        const val CUSTOM_PREFIX = "custom::"

        /** 内置兜底提示音的资源名（app/src/main/res/raw/reminder_tone.wav） */
        const val FALLBACK_RAW = "reminder_tone"

        /** 导入到铃声目录后，标题统一加这个前缀，便于从系统铃声列表里把自己筛掉 */
        private const val OWN_TITLE_PREFIX = "课程提醒·"

        val system = ReminderSound(SYSTEM_ID, "系统默认提示音")

        /** id → 可播放的 uri；系统默认返回 null（表示交给系统默认音） */
        fun uriOf(id: String): Uri? = when {
            id.startsWith(RINGTONE_PREFIX) -> Uri.parse(id.removePrefix(RINGTONE_PREFIX))
            id.startsWith(CUSTOM_PREFIX) -> Uri.parse(id.removePrefix(CUSTOM_PREFIX))
            else -> null
        }

        /**
         * 校验 uri 是否真的能被读出来。
         * 旧版本存过「基础媒体目录 URI」（没拼行 ID），这种 URI 打不开文件，
         * 直接交给渠道/播放器会变成静默通知，这里提前挡掉走兜底音。
         */
        fun canRead(context: Context, uri: Uri): Boolean = runCatching {
            context.contentResolver.openInputStream(uri)?.use { it.available() }
            true
        }.getOrDefault(false)

        /**
         * 内置兜底提示音（res/raw/reminder_tone.wav）。
         * 有些 ROM 把系统通知音设成"无"，或者渠道里存了个已经失效的 uri，
         * 这时用它保证"提醒一定有声音"。
         */
        fun fallbackUri(context: Context): Uri =
            Uri.parse("android.resource://${context.packageName}/raw/$FALLBACK_RAW")

        /** 系统符号 URI（content://settings/...）由系统解析，不需要也不应该 openInputStream 校验 */
        private fun isSymbolic(uri: Uri): Boolean =
            uri.authority == "settings" || uri.scheme == "settings"

        /**
         * 真正要播放 / 写进通知渠道的 uri，保证非空：
         * 自定义音 / 铃声库音 → 符号 URI 直接放行；普通媒体 URI 先校验能打开，
         * 打不开（旧版存的坏 URI、文件被删、媒体库未授权）就退回系统通知音；
         * 系统通知音也不可用时退回内置兜底音。
         */
        fun resolveUri(context: Context, id: String): Uri {
            uriOf(id)?.let { custom ->
                if (isSymbolic(custom) || canRead(context, custom)) return custom
            }
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)?.let { return it }
            return fallbackUri(context)
        }

        /**
         * 系统通知音列表，最多取 [limit] 条（各家机型 10~40 条不等，全列出来太长）。
         * 会跳过 App 自己导入的那些，避免和"已导入"重复显示。
         */
        fun systemList(context: Context, limit: Int = 15): List<ReminderSound> {
            val result = mutableListOf<ReminderSound>()
            val manager = RingtoneManager(context).apply { setType(RingtoneManager.TYPE_NOTIFICATION) }
            val cursor = runCatching { manager.cursor }.getOrNull() ?: return result
            cursor.use { c ->
                while (c.moveToNext() && result.size < limit) {
                    val title = c.getString(RingtoneManager.TITLE_COLUMN_INDEX)?.trim().orEmpty()
                    // 关键：URI_COLUMN_INDEX 只是基础媒体 URI，必须把 ID_COLUMN_INDEX
                    // 的行 ID 拼上去才是可播放的完整 URI（见 AOSP RingtoneManager.getUriFromCursor）
                    val base = c.getString(RingtoneManager.URI_COLUMN_INDEX)?.trim().orEmpty()
                    if (title.isEmpty() || base.isEmpty()) continue
                    if (title.startsWith(OWN_TITLE_PREFIX)) continue
                    val rowId = c.getLong(RingtoneManager.ID_COLUMN_INDEX)
                    // 个别 ROM 的 URI 列本身就带行 ID，避免重复拼接
                    val fullUri = if (base.endsWith("/$rowId")) base
                    else ContentUris.withAppendedId(Uri.parse(base), rowId).toString()
                    result += ReminderSound(RINGTONE_PREFIX + fullUri, title)
                }
            }
            return result.distinctBy { it.id }
        }

        // ---------------- 试听 ----------------

        private var player: MediaPlayer? = null

        /** 试听当前音；同一时间只播一个，播完自动释放。播放失败会退回内置提示音 */
        fun preview(context: Context, id: String) {
            stopPreview()
            play(context, resolveUri(context, id), false)
        }

        private fun play(context: Context, uri: Uri, retried: Boolean) {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            val mp = MediaPlayer()
            player = mp
            runCatching {
                mp.setAudioAttributes(attrs)
                mp.setOnPreparedListener { it.start() }
                mp.setOnCompletionListener { stopPreview() }
                mp.setOnErrorListener { _, _, _ ->
                    stopPreview()
                    if (!retried) play(context, fallbackUri(context), true)
                    true
                }
                mp.setDataSource(context, uri)
                mp.prepareAsync()
            }.onFailure {
                stopPreview()
                if (!retried) play(context, fallbackUri(context), true)
            }
        }

        fun stopPreview() {
            player?.let { mp ->
                runCatching { if (mp.isPlaying) mp.stop() }
                runCatching { mp.release() }
            }
            player = null
        }

        // ---------------- 导入 ----------------

        /**
         * 把用户选中的音频复制进系统「铃声」目录，返回可直接设为通知渠道声音的 ReminderSound。
         * 失败会抛异常，由调用方提示用户（个别机型限制写铃声目录）。
         */
        suspend fun import(context: Context, uri: Uri): ReminderSound = withContext(Dispatchers.IO) {
            val originName = queryDisplayName(context, uri) ?: "自定义提示音"
            val title = originName.substringBeforeLast('.').trim().ifBlank { "自定义提示音" }.take(32)
            val ext = originName.substringAfterLast('.', "").lowercase()
            val mime = context.contentResolver.getType(uri) ?: when (ext) {
                "wav" -> "audio/wav"
                "ogg", "opus" -> "audio/ogg"
                "m4a" -> "audio/mp4"
                "flac" -> "audio/flac"
                else -> "audio/mpeg"
            }
            val fileName = "campus_${System.currentTimeMillis()}.${ext.ifBlank { "mp3" }}"

            val values = ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Audio.Media.TITLE, OWN_TITLE_PREFIX + title)
                put(MediaStore.Audio.Media.MIME_TYPE, mime)
                put(MediaStore.Audio.Media.RELATIVE_PATH, "${Environment.DIRECTORY_RINGTONES}/CampusSchedule")
                put(MediaStore.Audio.Media.IS_PENDING, 1)
                put(MediaStore.Audio.Media.IS_NOTIFICATION, 1)
                put(MediaStore.Audio.Media.IS_RINGTONE, 0)
                put(MediaStore.Audio.Media.IS_ALARM, 0)
                put(MediaStore.Audio.Media.IS_MUSIC, 0)
            }
            val collection = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val newUri = context.contentResolver.insert(collection, values)
                ?: throw IllegalStateException("系统媒体库拒绝写入铃声目录")

            try {
                context.contentResolver.openOutputStream(newUri)?.use { out ->
                    val input = context.contentResolver.openInputStream(uri)
                        ?: throw IllegalStateException("无法读取所选音频")
                    input.use { it.copyTo(out) }
                } ?: throw IllegalStateException("无法写入铃声目录")
                val publish = ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }
                context.contentResolver.update(newUri, publish, null, null)
            } catch (e: Exception) {
                runCatching { context.contentResolver.delete(newUri, null, null) }
                throw e
            }

            ReminderSound(CUSTOM_PREFIX + newUri, title)
        }

        /** 换音时清掉上一份导入的文件，避免铃声目录越积越多 */
        fun deleteCustom(context: Context, id: String) {
            if (!id.startsWith(CUSTOM_PREFIX)) return
            val uri = Uri.parse(id.removePrefix(CUSTOM_PREFIX))
            runCatching { context.contentResolver.delete(uri, null, null) }
        }

        private fun queryDisplayName(context: Context, uri: Uri): String? =
            runCatching {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
            }.getOrNull()
    }
}
