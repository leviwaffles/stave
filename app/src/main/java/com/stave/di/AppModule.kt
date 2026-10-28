package com.stave.di

import android.content.Context
import androidx.room.Room
import com.stave.data.db.StaveDatabase
import com.stave.data.repository.CollectionRepositoryImpl
import com.stave.data.repository.ScoreRepositoryImpl
import com.stave.data.repository.SetlistRepositoryImpl
import com.stave.data.settings.SettingsRepository
import com.stave.data.settings.SettingsStore
import com.stave.domain.repository.CollectionRepository
import com.stave.domain.repository.ScoreRepository
import com.stave.domain.repository.SetlistRepository
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {
    @Provides
    @Singleton
    fun database(@ApplicationContext context: Context): StaveDatabase =
        Room.databaseBuilder(context, StaveDatabase::class.java, StaveDatabase.NAME).build()
}

@Module
@InstallIn(SingletonComponent::class)
abstract class RepositoryModule {
    @Binds abstract fun scores(impl: ScoreRepositoryImpl): ScoreRepository
    @Binds abstract fun setlists(impl: SetlistRepositoryImpl): SetlistRepository
    @Binds abstract fun collections(impl: CollectionRepositoryImpl): CollectionRepository
    @Binds abstract fun annotations(impl: com.stave.data.repository.AnnotationRepositoryImpl): com.stave.domain.repository.AnnotationRepository
    @Binds abstract fun settings(impl: SettingsRepository): SettingsStore
    @Binds abstract fun sounds(impl: com.stave.data.audio.NativeSoundBank): com.stave.data.audio.SoundBank
}
