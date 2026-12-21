package tv.own.owntv.features.settings

import java.text.DateFormat
import java.util.Date
import tv.own.owntv.core.database.entity.SourceEntity
import tv.own.owntv.core.model.SourceType
import tv.own.owntv.core.repository.connectionConfigurationKey

internal data class SourceExpiryKey(val sourceId: Long, val connectionRevision: String)

internal fun SourceEntity.expiryKey() = SourceExpiryKey(id, connectionConfigurationKey())

internal val SourceEntity.hasSubscriptionExpiry: Boolean
    get() = type == SourceType.XTREAM || type == SourceType.STALKER

internal fun Long.formattedExpiry(): String = DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(this))
