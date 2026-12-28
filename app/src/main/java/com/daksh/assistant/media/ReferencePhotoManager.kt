package com.daksh.assistant.media

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.widget.Toast
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

/**
 * Manages 1-2 user-selected reference face photos stored strictly inside app-private storage
 * (`filesDir/reference_photos/`). Never uploads photos anywhere automatically.
 */
object ReferencePhotoManager {

    const val MAX_PHOTOS = 2
    const val PKG_GEMINI = "com.google.android.apps.bard"
    const val PKG_CHATGPT = "com.openai.chatgpt"
    private const val DIR_NAME = "reference_photos"
    private const val MAX_DIM_PX = 1280

    private val _photosFlow = MutableStateFlow<List<File>>(emptyList())
    val photosFlow: StateFlow<List<File>> = _photosFlow.asStateFlow()

    fun getPhotosDir(context: Context): File {
        val dir = File(context.applicationContext.filesDir, DIR_NAME)
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun refresh(context: Context): List<File> {
        val dir = getPhotosDir(context)
        val files = dir.listFiles { f ->
            f.isFile && (f.name.endsWith(".jpg", true) || f.name.endsWith(".jpeg", true) || f.name.endsWith(".png", true))
        }?.sortedBy { it.name }.orEmpty().take(MAX_PHOTOS)
        _photosFlow.value = files
        return files
    }

    fun getSavedPhotos(context: Context): List<File> {
        val cached = _photosFlow.value.filter { it.exists() && it.length() > 0L }
        return if (cached.isNotEmpty()) cached else refresh(context)
    }

    suspend fun saveFromUri(context: Context, sourceUri: Uri, slotIndex: Int): File? = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val safeSlot = slotIndex.coerceIn(1, MAX_PHOTOS)
        val outFile = File(getPhotosDir(appCtx), "face_$safeSlot.jpg")
        runCatching {
            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            appCtx.contentResolver.openInputStream(sourceUri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, boundsOpts)
            }
            var sampleSize = 1
            val maxSide = maxOf(boundsOpts.outWidth, boundsOpts.outHeight)
            while (maxSide / sampleSize > MAX_DIM_PX * 2) {
                sampleSize *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            val rawBitmap = appCtx.contentResolver.openInputStream(sourceUri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, decodeOpts)
            } ?: return@withContext null

            val scaled = scaleDownIfNeeded(rawBitmap, MAX_DIM_PX)
            FileOutputStream(outFile).use { fos ->
                scaled.compress(Bitmap.CompressFormat.JPEG, 90, fos)
                fos.flush()
            }
            if (scaled !== rawBitmap) rawBitmap.recycle()
            scaled.recycle()
            refresh(appCtx)
            outFile
        }.getOrNull()
    }

    fun deletePhoto(context: Context, fileName: String) {
        val target = File(getPhotosDir(context), fileName)
        runCatching {
            if (target.exists()) target.delete()
        }
        refresh(context)
    }

    fun sharePromptAndOptionalFace(
        context: Context,
        targetPackage: String,
        targetAppName: String,
        promptText: String,
        includeSavedPhoto: Boolean,
    ) {
        val appCtx = context.applicationContext
        val cleanPrompt = promptText.trim()
        // Always copy prompt to clipboard first so user can paste immediately even if target app ignores EXTRA_TEXT
        runCatching {
            val cm = appCtx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText("DAKSH Prompt", cleanPrompt))
        }

        val savedFile = if (includeSavedPhoto) getSavedPhotos(appCtx).firstOrNull() else null
        if (savedFile != null && savedFile.exists()) {
            val uri = runCatching {
                FileProvider.getUriForFile(appCtx, "${appCtx.packageName}.fileprovider", savedFile)
            }.getOrNull()
            if (uri != null) {
                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "image/jpeg"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_TEXT, cleanPrompt)
                    clipData = ClipData.newUri(appCtx.contentResolver, "Reference Photo", uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                    setPackage(targetPackage)
                }
                val launchedTargeted = runCatching {
                    appCtx.startActivity(shareIntent)
                    true
                }.getOrDefault(false)
                if (launchedTargeted) {
                    Toast.makeText(appCtx, "प्रॉम्प्ट कॉपी और फोटो $targetAppName में भेजा गया!", Toast.LENGTH_SHORT).show()
                    return
                }
                // App not installed -> fall back to Android share sheet with photo + prompt
                val chooser = Intent.createChooser(
                    Intent(shareIntent).apply { setPackage(null) },
                    "$targetAppName नहीं मिला — शेयर करने के लिए ऐप चुनें",
                ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
                val launchedChooser = runCatching {
                    appCtx.startActivity(chooser)
                    true
                }.getOrDefault(false)
                if (launchedChooser) {
                    Toast.makeText(appCtx, "प्रॉम्प्ट कॉपी हो गया — ऐप चुनें।", Toast.LENGTH_SHORT).show()
                    return
                }
            }
        }

        // Open target app cleanly with prompt copied to clipboard
        val launchIntent = appCtx.packageManager.getLaunchIntentForPackage(targetPackage)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val opened = launchIntent?.let {
            runCatching {
                appCtx.startActivity(it)
                true
            }.getOrDefault(false)
        } ?: false
        if (opened) {
            Toast.makeText(appCtx, "प्रॉम्प्ट कॉपी हो गया — $targetAppName में पेस्ट करें!", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(appCtx, "प्रॉम्प्ट कॉपी हो गया! ($targetAppName इंस्टॉल नहीं है)", Toast.LENGTH_LONG).show()
        }
    }

    private fun scaleDownIfNeeded(bitmap: Bitmap, maxDim: Int): Bitmap {
        val w = bitmap.width
        val h = bitmap.height
        val longest = maxOf(w, h)
        if (longest <= maxDim || w <= 0 || h <= 0) return bitmap
        val ratio = maxDim.toFloat() / longest.toFloat()
        val nw = (w * ratio).toInt().coerceAtLeast(1)
        val nh = (h * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, nw, nh, true)
    }
}
