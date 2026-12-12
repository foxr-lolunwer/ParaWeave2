package dev.foxr.paraweave.intellij

import com.intellij.DynamicBundle

object EfdfBundle : DynamicBundle("messages.EfdfBundle") {
    fun message(key: String, vararg arguments: Any): String = getMessage(key, *arguments)
}
