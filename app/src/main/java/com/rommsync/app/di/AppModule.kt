package com.rommsync.app.di

import android.content.Context
import androidx.room.Room
import com.rommsync.app.BuildConfig
import com.rommsync.app.data.local.AppDatabase
import com.rommsync.app.data.remote.AuthInterceptor
import com.rommsync.app.data.remote.BaseUrlInterceptor
import com.rommsync.app.data.remote.RommApi
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.util.concurrent.TimeUnit
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {
    @Provides @Singleton
    fun database(@ApplicationContext context: Context): AppDatabase =
        Room.databaseBuilder(context, AppDatabase::class.java, AppDatabase.NAME)
            .fallbackToDestructiveMigrationOnDowngrade()
            .build()

    @Provides fun platformDao(db: AppDatabase) = db.platformDao()
    @Provides fun romManifestDao(db: AppDatabase) = db.romManifestDao()
    @Provides fun localRomDao(db: AppDatabase) = db.localRomDao()
    @Provides fun emulatorProfileDao(db: AppDatabase) = db.emulatorProfileDao()
    @Provides fun syncStateDao(db: AppDatabase) = db.syncStateDao()
    @Provides fun pendingConflictDao(db: AppDatabase) = db.pendingConflictDao()
    @Provides fun syncLogDao(db: AppDatabase) = db.syncLogDao()
    @Provides fun pendingTransferDao(db: AppDatabase) = db.pendingTransferDao()
}

@Module
@InstallIn(SingletonComponent::class)
object NetworkModule {
    @Provides @Singleton
    fun json(): Json = Json { ignoreUnknownKeys = true; explicitNulls = false; isLenient = true }

    @Provides @Singleton
    fun okHttp(baseUrl: BaseUrlInterceptor, auth: AuthInterceptor): OkHttpClient =
        OkHttpClient.Builder()
            .addInterceptor(baseUrl)
            .addInterceptor(auth)
            .apply {
                if (BuildConfig.DEBUG) addInterceptor(HttpLoggingInterceptor().apply {
                    // HEADERS only: BODY would buffer multi-GB ROMs into memory.
                    level = HttpLoggingInterceptor.Level.BASIC
                    redactHeader("Authorization")
                })
            }
            // Folder games fetch several small files at once, reusing their connections.
            .dispatcher(Dispatcher().apply { maxRequestsPerHost = 16 })
            .connectionPool(ConnectionPool(16, 5, TimeUnit.MINUTES))
            .connectTimeout(20, TimeUnit.SECONDS)
            // Long reads/writes: RomM may take a while to assemble a 20 GB upload on /complete.
            .readTimeout(5, TimeUnit.MINUTES)
            .writeTimeout(5, TimeUnit.MINUTES)
            .retryOnConnectionFailure(true)
            .build()

    @Provides @Singleton
    fun retrofit(client: OkHttpClient, json: Json): Retrofit = Retrofit.Builder()
        .baseUrl(BaseUrlInterceptor.PLACEHOLDER_BASE)
        .client(client)
        .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
        .build()

    @Provides @Singleton
    fun api(retrofit: Retrofit): RommApi = retrofit.create(RommApi::class.java)
}
