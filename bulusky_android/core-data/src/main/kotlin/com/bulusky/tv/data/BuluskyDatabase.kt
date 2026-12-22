package com.bulusky.tv.data

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "subscriptions")
data class SubscriptionEntity(
    @PrimaryKey val id: String,
    val name: String,
    val sourceType: String,
    val sourceUrlMasked: String,
    val epgUrl: String?,
    val enabled: Boolean,
    val lastRefreshAt: String?,
    val lastStatus: String,
    val channelCount: Int,
    val credentialRef: String?,
    val createdAt: String,
    val updatedAt: String
)

@Entity(
    tableName = "channels",
    foreignKeys = [
        ForeignKey(
            entity = SubscriptionEntity::class,
            parentColumns = ["id"],
            childColumns = ["subscriptionId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index("subscriptionId"),
        Index("category"),
        Index("tvgId"),
        Index(value = ["subscriptionId", "channelKey"], unique = true)
    ]
)
data class ChannelEntity(
    @PrimaryKey val id: String,
    val channelKey: String,
    val subscriptionId: String,
    val name: String,
    val streamUrl: String,
    val tvgId: String?,
    val logoUrl: String?,
    val rawGroup: String?,
    val category: String,
    val categoryManualOverride: Boolean,
    val status: String,
    val statusMessage: String?,
    val httpHeadersJson: String
)

// Uses stable channelKey so refreshing a subscription never wipes user favorites.
@Entity(
    tableName = "favorites",
    indices = [Index(value = ["channelKey"], unique = true)]
)
data class FavoriteEntity(
    @PrimaryKey val id: String,
    val channelKey: String,
    val subscriptionId: String?,
    val channelName: String,
    val createdAt: String
)

@Entity(
    tableName = "epg_programs",
    indices = [Index(value = ["channelTvgId", "startUtc", "endUtc"])]
)
data class EpgProgramEntity(
    @PrimaryKey val id: String,
    val channelTvgId: String,
    val title: String,
    val description: String?,
    val category: String?,
    val startUtc: String,
    val endUtc: String
)

@Dao
interface SubscriptionDao {
    @Query("SELECT * FROM subscriptions ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<SubscriptionEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(item: SubscriptionEntity)

    @Query("DELETE FROM subscriptions WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Dao
interface ChannelDao {
    @Query("SELECT * FROM channels WHERE category = :category ORDER BY name ASC")
    fun observeByCategory(category: String): Flow<List<ChannelEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<ChannelEntity>)

    @Query("DELETE FROM channels WHERE subscriptionId = :subscriptionId")
    suspend fun deleteBySubscription(subscriptionId: String)
}

@Dao
interface FavoriteDao {
    @Query("SELECT * FROM favorites ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<FavoriteEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun addFavorite(item: FavoriteEntity)

    @Query("DELETE FROM favorites WHERE channelKey = :channelKey")
    suspend fun removeFavorite(channelKey: String)
}

@Database(
    entities = [
        SubscriptionEntity::class,
        ChannelEntity::class,
        FavoriteEntity::class,
        EpgProgramEntity::class
    ],
    version = 1,
    exportSchema = false
)
abstract class BuluskyDatabase : RoomDatabase() {
    abstract fun subscriptionDao(): SubscriptionDao
    abstract fun channelDao(): ChannelDao
    abstract fun favoriteDao(): FavoriteDao
}
