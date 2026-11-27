package org.unityconnect.companion

import android.content.ContentResolver
import android.database.Cursor
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.net.Uri
import java.lang.reflect.Modifier
import org.json.JSONObject

/** Read only for the selected item. No metadata database, export, or URI cache. */
internal object GalleryMetadata {
 private val exifTags by lazy {
  ExifInterface::class.java.fields.filter { Modifier.isStatic(it.modifiers) && it.type == String::class.java && it.name.startsWith("TAG_") }
   .mapNotNull { runCatching { it.get(null) as? String }.getOrNull() }.distinct().sorted()
 }
 private val videoKeys by lazy {
  MediaMetadataRetriever::class.java.fields.filter { Modifier.isStatic(it.modifiers) && it.type == Int::class.javaPrimitiveType && it.name.startsWith("METADATA_KEY_") }
   .mapNotNull { field -> runCatching { field.getInt(null) to field.name.removePrefix("METADATA_KEY_").lowercase() }.getOrNull() }
 }
 private fun bounded(target: JSONObject, key: String, value: Any): Boolean {
  target.put(key, value)
  if (target.toString().toByteArray(Charsets.UTF_8).size <= 16 * 1024) return true
  target.remove(key)
  return false
 }
 fun read(resolver: ContentResolver, uri: Uri, token: String): JSONObject {
  val result = JSONObject().put("id", token)
  val fields = JSONObject()
  resolver.query(uri, null, null, null, null)?.use { cursor ->
   check(cursor.moveToFirst()) { "This item is no longer available" }
   for (index in 0 until cursor.columnCount) {
    val key = cursor.getColumnName(index)
    // _data is a private, often unusable filesystem path, not a shareable URI.
    if (key == "_data" || cursor.isNull(index)) continue
    val value: Any = when (cursor.getType(index)) {
     Cursor.FIELD_TYPE_INTEGER -> cursor.getLong(index)
     Cursor.FIELD_TYPE_FLOAT -> cursor.getDouble(index)
     Cursor.FIELD_TYPE_BLOB -> continue
     else -> Protocol.text(cursor.getString(index).orEmpty(), 2048)
    }
    if (!bounded(fields, key, value)) result.put("metadata_truncated", true)
   }
  } ?: error("This item is no longer available")
  result.put("media_store", fields)
  for ((source, target) in listOf("_display_name" to "name", "_size" to "size", "mime_type" to "mime",
    "width" to "width", "height" to "height", "duration" to "duration", "datetaken" to "taken_at")) {
   if (fields.has(source)) result.put(target, fields.get(source))
  }
  val video = uri.path.orEmpty().contains("/video/")
  result.put("kind", if (video) "video" else "image")
  if (video) {
   val retriever = MediaMetadataRetriever()
   try {
    resolver.openFileDescriptor(uri, "r")?.use { fd ->
     retriever.setDataSource(fd.fileDescriptor)
     // Extraction happens while the provider descriptor is open.
     val details = JSONObject()
     for ((key, label) in videoKeys) {
      runCatching { retriever.extractMetadata(key) }.getOrNull()?.let {
       if (!bounded(details, label, Protocol.text(it, 2048))) result.put("metadata_truncated", true)
      }
     }
     result.put("video", details)
    }
   } catch (_: Exception) { result.put("video_metadata_unavailable", true) }
   finally { retriever.release() }
  } else {
   try {
    resolver.openFileDescriptor(uri, "r")?.use { fd ->
     val exif = ExifInterface(fd.fileDescriptor)
     val details = JSONObject()
     for (tag in exifTags) {
      exif.getAttribute(tag)?.let {
       if (!bounded(details, tag, Protocol.text(it, 2048))) result.put("metadata_truncated", true)
      }
     }
     result.put("exif", details)
    }
   } catch (_: Exception) { result.put("exif_unavailable", true) }
  }
  return result
 }
}
