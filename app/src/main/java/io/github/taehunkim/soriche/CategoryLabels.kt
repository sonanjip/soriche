package io.github.taehunkim.soriche

import android.content.Context
import android.content.res.Configuration
import io.github.taehunkim.soriche.rules.Category
import java.util.Locale

internal val builtInCategories = mapOf(
    "ads" to (R.string.cat_ads to R.string.desc_ads),
    "groups" to (R.string.cat_groups to R.string.desc_groups),
    "personal" to (R.string.cat_personal to R.string.desc_personal),
    "utility" to (R.string.cat_utility to R.string.desc_utility),
    "other" to (R.string.cat_other to R.string.desc_other),
)

internal fun Category.localizedDefaults(context: Context): Category {
    val (nameId, descriptionId) = builtInCategories[id] ?: return this
    val translations = listOf(Locale.ENGLISH, Locale.KOREAN).map {
        context.createConfigurationContext(Configuration(context.resources.configuration).apply { setLocale(it) })
    }
    fun localize(value: String, resource: Int): String =
        if (translations.any { value == it.getString(resource) }) context.getString(resource) else value
    return copy(name = localize(name, nameId), description = localize(description, descriptionId))
}
