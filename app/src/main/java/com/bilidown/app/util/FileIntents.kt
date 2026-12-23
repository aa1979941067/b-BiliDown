package com.bilidown.app.util

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File

object FileIntents {
    private fun uri(context: Context, path: String): Uri? {
        val f = File(path)
        if (!f.exists()) return null
        return try {
            FileProvider.getUriForFile(context, context.packageName + ".fileprovider", f)
        } catch (_: Exception) {
            null
        }
    }

    fun exists(path: String): Boolean = File(path).exists()

    fun open(context: Context, path: String, audio: Boolean): Boolean {
        val u = uri(context, path) ?: return false
        val i = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(u, if (audio) "audio/*" else "video/*")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            context.startActivity(i)
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: Exception) {
            false
        }
    }

    fun share(context: Context, path: String, audio: Boolean): Boolean {
        val u = uri(context, path) ?: return false
        val i = Intent(Intent.ACTION_SEND).apply {
            type = if (audio) "audio/*" else "video/*"
            putExtra(Intent.EXTRA_STREAM, u)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(i, "分享").apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
        return try {
            context.startActivity(chooser)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun deleteFile(path: String): Boolean {
        val f = File(path)
        return !f.exists() || f.delete()
    }
}
