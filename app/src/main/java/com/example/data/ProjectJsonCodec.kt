package com.example.data

import com.example.domain.*
import org.json.JSONArray
import org.json.JSONObject

object ProjectJsonCodec {

    fun toJson(project: DvdProject): JSONObject {
        val root = JSONObject()
        root.put("schemaVersion", 3)
        root.put("id", project.id)
        root.put("name", project.name)
        root.put("discLabel", project.discLabel)
        root.put("mode", project.mode.name)
        root.put("outputMode", project.outputMode.name)
        root.put("verifyAfterBuild", project.verifyAfterBuild)
        root.put("capacityPreset", project.capacityPreset.name)
        root.put("customCapacityBytes", project.customCapacityBytes)
        root.put("createdAtMs", project.createdAtMs)
        root.put("updatedAtMs", project.updatedAtMs)
        root.put("albumTitle", project.albumTitle)
        root.put("albumArtist", project.albumArtist)
        root.put("hybridVideoTs", project.hybridVideoTs)
        root.put("dvdaCodec", project.dvdaCodec.name)
        root.put("dvdaMlpStereoDownmix", project.dvdaMlpStereoDownmix)
        root.put("dvdaMlpAutoFallback", project.dvdaMlpAutoFallback)
        root.put("safWorkspaceDirUri", project.safWorkspaceDirUri)
        root.put("outputFolderUri", project.outputFolderUri)
        root.put("videoDefaults", settingsToJson(project.videoDefaults))

        val titlesArr = JSONArray()
        project.videoTitles.forEach { t ->
            titlesArr.put(JSONObject().apply {
                put("id", t.id)
                put("titleNumber", t.titleNumber)
                put("titleName", t.titleName)
                put("fileName", t.fileName)
                put("sourceUri", t.sourceUri)
                put("localCachedPath", t.localCachedPath)
                put("durationMs", t.durationMs)
                put("fileSizeBytes", t.fileSizeBytes)
                put("width", t.width)
                put("height", t.height)
                put("fps", t.fps)
                put("avgFps", t.avgFps)
                put("fieldOrder", t.fieldOrder)
                put("timeBase", t.timeBase)
                put("sourceSar", t.sourceSar)
                put("sourceDar", t.sourceDar)
                put("bitrateKbps", t.bitrateKbps)
                put("sourceVideoCodec", t.sourceVideoCodec)
                put("sourceAudioCodec", t.sourceAudioCodec)
                put("sourceAudioRateHz", t.sourceAudioRateHz)
                put("mimeType", t.mimeType)
                put("remuxCompatible", t.remuxCompatible)
                put("remuxEnabled", t.remuxEnabled)
                put("isSlideshow", t.isSlideshow)
                val dasArr = JSONArray()
                t.detectedAudioStreams.forEach { d ->
                    dasArr.put(JSONObject().apply {
                        put("audioIndex", d.audioIndex)
                        put("containerStreamIndex", d.containerStreamIndex)
                        put("codec", d.codec)
                        put("channels", d.channels)
                        put("channelLayout", d.channelLayout)
                        put("sampleRateHz", d.sampleRateHz)
                        put("bitrateKbps", d.bitrateKbps)
                        put("durationMs", d.durationMs)
                        put("language", d.language)
                        put("title", d.title)
                    })
                }
                put("detectedAudioStreams", dasArr)
                val dssArr = JSONArray()
                t.detectedSubtitleStreams.forEach { d ->
                    dssArr.put(JSONObject().apply {
                        put("subtitleIndex", d.subtitleIndex)
                        put("containerStreamIndex", d.containerStreamIndex)
                        put("codec", d.codec)
                        put("language", d.language)
                        put("title", d.title)
                    })
                }
                put("detectedSubtitleStreams", dssArr)
                val asArr = JSONArray()
                t.audioStreams.forEach { s ->
                    asArr.put(JSONObject().apply {
                        put("id", s.id)
                        put("sourceStreamIndex", s.sourceStreamIndex)
                        put("originalCodec", s.originalCodec)
                        put("language", s.language)
                        put("codec", s.codec)
                        put("channels", s.channels)
                        put("sourceChannels", s.sourceChannels)
                        put("sampleRateHz", s.sampleRateHz)
                        put("bitrateKbps", s.bitrateKbps)
                        put("delayMs", s.delayMs)
                        put("durationMs", s.durationMs)
                        put("isDefault", s.isDefault)
                    })
                }
                put("audioStreams", asArr)
                put("settings", settingsToJson(t.settings))
            })
        }
        root.put("videoTitles", titlesArr)

        val audioArr = JSONArray()
        project.audioTracks.forEach { a ->
            audioArr.put(JSONObject().apply {
                put("id", a.id)
                put("groupNumber", a.groupNumber)
                put("trackNumber", a.trackNumber)
                put("fileName", a.fileName)
                put("sourceUri", a.sourceUri)
                put("localCachedPath", a.localCachedPath)
                put("title", a.title)
                put("artist", a.artist)
                put("album", a.album)
                put("durationMs", a.durationMs)
                put("sampleRateHz", a.sampleRateHz)
                put("bitDepth", a.bitDepth)
                put("channels", a.channels)
                put("fileSizeBytes", a.fileSizeBytes)
                put("format", a.format)
                put("codec", a.codec.name)
                put("mlpExperimental", a.mlpExperimental)
            })
        }
        root.put("audioTracks", audioArr)

        val chapArr = JSONArray()
        project.chapters.forEach { c ->
            chapArr.put(JSONObject().apply {
                put("id", c.id)
                put("titleId", c.titleId)
                put("name", c.name)
                put("timestampMs", c.timestampMs)
                put("thumbnailPath", c.thumbnailPath)
            })
        }
        root.put("chapters", chapArr)

        val subArr = JSONArray()
        project.subtitles.forEach { s ->
            subArr.put(JSONObject().apply {
                put("id", s.id)
                put("titleId", s.titleId)
                put("trackName", s.trackName)
                put("fileName", s.fileName)
                put("sourceUri", s.sourceUri)
                put("language", s.language)
                put("isDefault", s.isDefault)
                put("isForced", s.isForced)
                put("syncOffsetMs", s.syncOffsetMs)
                put("isImageBased", s.isImageBased)
                put("verticalOffsetPx", s.verticalOffsetPx)
                put("style", subtitleStyleToJson(s.style))
                val cuesArr = JSONArray()
                s.cues.forEach { cue ->
                    cuesArr.put(JSONObject().apply {
                        put("index", cue.index)
                        put("startMs", cue.startMs)
                        put("endMs", cue.endMs)
                        put("text", cue.text)
                    })
                }
                put("cues", cuesArr)
            })
        }
        root.put("subtitles", subArr)

        root.put("menuConfig", JSONObject().apply {
            put("enabled", project.menuConfig.enabled)
            put("menuType", project.menuConfig.menuType)
            put("templateName", project.menuConfig.templateName)
            put("aspectRatio", project.menuConfig.aspectRatio)
            put("backgroundTitle", project.menuConfig.backgroundTitle)
            put("backgroundSubtitle", project.menuConfig.backgroundSubtitle)
            put("backgroundImageUri", project.menuConfig.backgroundImageUri)
            put("backgroundMusicUri", project.menuConfig.backgroundMusicUri)
            put("highlightColorHex", project.menuConfig.highlightColorHex)
            put("selectColorHex", project.menuConfig.selectColorHex)
            put("includeThumbnails", project.menuConfig.includeThumbnails)
            put("hasMotionBackground", project.menuConfig.hasMotionBackground)
            val btnArr = JSONArray()
            project.menuConfig.buttons.forEach { b ->
                btnArr.put(JSONObject().apply {
                    put("id", b.id)
                    put("label", b.label)
                    put("targetType", b.targetType)
                    put("targetIndex", b.targetIndex)
                    put("xPercent", b.xPercent)
                    put("yPercent", b.yPercent)
                })
            }
            put("buttons", btnArr)
        })

        root.put("slideshow", JSONObject().apply {
            put("titleName", project.slideshow.titleName)
            put("secondsPerSlide", project.slideshow.secondsPerSlide)
            put("backgroundMusicUri", project.slideshow.backgroundMusicUri)
            val imgArr = JSONArray()
            project.slideshow.imageUris.forEach { imgArr.put(it) }
            put("imageUris", imgArr)
        })

        root.put("checkpoint", JSONObject().apply {
            put("workDirPath", project.checkpoint.workDirPath)
            put("folderOutputPath", project.checkpoint.folderOutputPath)
            put("isoOutputPath", project.checkpoint.isoOutputPath)
            put("verifyAfterBuild", project.checkpoint.verifyAfterBuild)
            put("lastUpdatedMs", project.checkpoint.lastUpdatedMs)
            val stepsArr = JSONArray()
            project.checkpoint.completedSteps.forEach { stepsArr.put(it) }
            put("completedSteps", stepsArr)
        })

        val assetsArr = JSONArray()
        project.trackedAssets.forEach { a ->
            assetsArr.put(JSONObject().apply {
                put("id", a.id)
                put("kind", a.kind.name)
                put("refId", a.refId)
                put("displayName", a.displayName)
                put("sourceUri", a.sourceUri)
                put("cachedPath", a.cachedPath)
                put("sizeBytes", a.sizeBytes)
                put("addedAtMs", a.addedAtMs)
                put("lastVerifiedMs", a.lastVerifiedMs)
                put("status", a.status.name)
            })
        }
        root.put("trackedAssets", assetsArr)

        return root
    }

    fun fromJson(json: JSONObject, savedFilePath: String = ""): DvdProject {
        val defaults = json.optJSONObject("videoDefaults")?.let { settingsFromJson(it) } ?: VideoConversionSettings()
        val titles = mutableListOf<VideoTitle>()
        json.optJSONArray("videoTitles")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val streams = mutableListOf<VideoAudioStream>()
                o.optJSONArray("audioStreams")?.let { sa ->
                    for (j in 0 until sa.length()) {
                        val so = sa.getJSONObject(j)
                        streams.add(
                            VideoAudioStream(
                                id = so.optString("id").ifBlank { java.util.UUID.randomUUID().toString() },
                                sourceStreamIndex = so.optInt("sourceStreamIndex", j),
                                originalCodec = so.optString("originalCodec"),
                                language = so.optString("language", "en"),
                                codec = so.optString("codec", "AC-3"),
                                channels = so.optInt("channels", 2),
                                sourceChannels = so.optInt("sourceChannels", so.optInt("channels", 2)),
                                sampleRateHz = so.optInt("sampleRateHz", 48000),
                                bitrateKbps = so.optInt("bitrateKbps", 224),
                                delayMs = so.optInt("delayMs", 0),
                                durationMs = so.optLong("durationMs", 0L),
                                isDefault = so.optBoolean("isDefault", j == 0)
                            )
                        )
                    }
                }
                val detectedAudio = mutableListOf<DetectedAudioStream>()
                o.optJSONArray("detectedAudioStreams")?.let { da ->
                    for (j in 0 until da.length()) {
                        val d = da.getJSONObject(j)
                        detectedAudio.add(
                            DetectedAudioStream(
                                audioIndex = d.optInt("audioIndex", j),
                                containerStreamIndex = d.optInt("containerStreamIndex", j),
                                codec = d.optString("codec"),
                                channels = d.optInt("channels", 2),
                                channelLayout = d.optString("channelLayout", "stereo"),
                                sampleRateHz = d.optInt("sampleRateHz", 48000),
                                bitrateKbps = d.optInt("bitrateKbps", 0),
                                durationMs = d.optLong("durationMs", 0L),
                                language = d.optString("language"),
                                title = d.optString("title")
                            )
                        )
                    }
                }
                val detectedSubs = mutableListOf<DetectedSubtitleStream>()
                o.optJSONArray("detectedSubtitleStreams")?.let { ds ->
                    for (j in 0 until ds.length()) {
                        val d = ds.getJSONObject(j)
                        detectedSubs.add(
                            DetectedSubtitleStream(
                                subtitleIndex = d.optInt("subtitleIndex", j),
                                containerStreamIndex = d.optInt("containerStreamIndex", j),
                                codec = d.optString("codec"),
                                language = d.optString("language"),
                                title = d.optString("title")
                            )
                        )
                    }
                }
                titles.add(
                    VideoTitle(
                        id = o.optString("id"),
                        titleNumber = o.optInt("titleNumber", i + 1),
                        titleName = o.optString("titleName", "Title ${i + 1}"),
                        fileName = o.optString("fileName"),
                        sourceUri = o.optString("sourceUri"),
                        localCachedPath = o.optString("localCachedPath"),
                        durationMs = o.optLong("durationMs", 0L),
                        fileSizeBytes = o.optLong("fileSizeBytes", 0L),
                        width = o.optInt("width", 0),
                        height = o.optInt("height", 0),
                        fps = o.optDouble("fps", 29.97),
                        avgFps = o.optDouble("avgFps", 0.0),
                        fieldOrder = o.optString("fieldOrder"),
                        timeBase = o.optString("timeBase"),
                        sourceSar = o.optString("sourceSar"),
                        sourceDar = o.optString("sourceDar"),
                        bitrateKbps = o.optInt("bitrateKbps", 0),
                        sourceVideoCodec = o.optString("sourceVideoCodec"),
                        sourceAudioCodec = o.optString("sourceAudioCodec"),
                        sourceAudioRateHz = o.optInt("sourceAudioRateHz", 48000),
                        mimeType = o.optString("mimeType"),
                        remuxCompatible = o.optBoolean("remuxCompatible", false),
                        remuxEnabled = o.optBoolean("remuxEnabled", false),
                        isSlideshow = o.optBoolean("isSlideshow", false),
                        detectedAudioStreams = detectedAudio,
                        detectedSubtitleStreams = detectedSubs,
                        audioStreams = streams.ifEmpty { listOf(VideoAudioStream(isDefault = true)) },
                        settings = o.optJSONObject("settings")?.let { settingsFromJson(it) } ?: defaults
                    )
                )
            }
        }

        val audio = mutableListOf<AudioTrack>()
        json.optJSONArray("audioTracks")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                audio.add(
                    AudioTrack(
                        id = o.optString("id"),
                        groupNumber = o.optInt("groupNumber", 1),
                        trackNumber = o.optInt("trackNumber", i + 1),
                        fileName = o.optString("fileName"),
                        sourceUri = o.optString("sourceUri"),
                        localCachedPath = o.optString("localCachedPath"),
                        title = o.optString("title", "Track ${i + 1}"),
                        artist = o.optString("artist"),
                        album = o.optString("album"),
                        durationMs = o.optLong("durationMs", 0L),
                        sampleRateHz = o.optInt("sampleRateHz", 96000),
                        bitDepth = o.optInt("bitDepth", 24),
                        channels = o.optInt("channels", 2),
                        fileSizeBytes = o.optLong("fileSizeBytes", 0L),
                        format = o.optString("format", "WAV"),
                        codec = runCatching { DvdaAudioCodecOption.valueOf(o.optString("codec")) }
                            .getOrDefault(if (o.optBoolean("mlpExperimental", false)) DvdaAudioCodecOption.MLP else DvdaAudioCodecOption.LPCM),
                        mlpExperimental = o.optBoolean("mlpExperimental", false)
                    )
                )
            }
        }

        val chapters = mutableListOf<ChapterEntry>()
        json.optJSONArray("chapters")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                chapters.add(
                    ChapterEntry(
                        id = o.optString("id"),
                        titleId = o.optString("titleId"),
                        name = o.optString("name", "Chapter ${i + 1}"),
                        timestampMs = o.optLong("timestampMs", 0L),
                        thumbnailPath = o.optString("thumbnailPath")
                    )
                )
            }
        }

        val subs = mutableListOf<SubtitleTrack>()
        json.optJSONArray("subtitles")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val cues = mutableListOf<SubtitleCue>()
                o.optJSONArray("cues")?.let { ca ->
                    for (j in 0 until ca.length()) {
                        val c = ca.getJSONObject(j)
                        cues.add(
                            SubtitleCue(
                                index = c.optInt("index", j + 1),
                                startMs = c.optLong("startMs", 0L),
                                endMs = c.optLong("endMs", 0L),
                                text = c.optString("text")
                            )
                        )
                    }
                }
                val vOffset = o.optInt("verticalOffsetPx", 44)
                val parsedStyle = o.optJSONObject("style")?.let { subtitleStyleFromJson(it) }
                    ?: SubtitleStyle(bottomMarginPx = vOffset)
                subs.add(
                    SubtitleTrack(
                        id = o.optString("id"),
                        titleId = o.optString("titleId"),
                        trackName = o.optString("trackName"),
                        fileName = o.optString("fileName"),
                        sourceUri = o.optString("sourceUri"),
                        language = o.optString("language", "en"),
                        isDefault = o.optBoolean("isDefault", i == 0),
                        isForced = o.optBoolean("isForced", false),
                        syncOffsetMs = o.optLong("syncOffsetMs", 0L),
                        isImageBased = o.optBoolean("isImageBased", false),
                        cues = cues,
                        verticalOffsetPx = vOffset,
                        style = parsedStyle
                    )
                )
            }
        }

        val menuConfig = json.optJSONObject("menuConfig")?.let { m ->
            val btns = mutableListOf<MenuButton>()
            m.optJSONArray("buttons")?.let { ba ->
                for (i in 0 until ba.length()) {
                    val b = ba.getJSONObject(i)
                    btns.add(
                        MenuButton(
                            id = b.optString("id"),
                            label = b.optString("label", "Button ${i + 1}"),
                            targetType = b.optString("targetType", "TITLE"),
                            targetIndex = b.optInt("targetIndex", 1),
                            xPercent = b.optInt("xPercent", 12),
                            yPercent = b.optInt("yPercent", 40)
                        )
                    )
                }
            }
            MenuConfig(
                enabled = m.optBoolean("enabled", true),
                menuType = m.optString("menuType", "Main Menu"),
                templateName = m.optString("templateName", "Classic Indigo Title Menu"),
                aspectRatio = m.optString("aspectRatio", "16:9"),
                backgroundTitle = m.optString("backgroundTitle", "DVD Video/Audio Author"),
                backgroundSubtitle = m.optString("backgroundSubtitle", "Select a title or chapter"),
                backgroundImageUri = m.optString("backgroundImageUri"),
                backgroundMusicUri = m.optString("backgroundMusicUri"),
                highlightColorHex = m.optString("highlightColorHex", "#FFEB3B"),
                selectColorHex = m.optString("selectColorHex", "#FF4081"),
                includeThumbnails = m.optBoolean("includeThumbnails", true),
                hasMotionBackground = m.optBoolean("hasMotionBackground", false),
                buttons = btns
            )
        } ?: MenuConfig()

        val slideshow = json.optJSONObject("slideshow")?.let { s ->
            val imgs = mutableListOf<String>()
            s.optJSONArray("imageUris")?.let { ia ->
                for (i in 0 until ia.length()) imgs.add(ia.getString(i))
            }
            SlideshowProjectSpec(
                titleName = s.optString("titleName", "Photo Slideshow"),
                imageUris = imgs,
                secondsPerSlide = s.optDouble("secondsPerSlide", 4.0),
                backgroundMusicUri = s.optString("backgroundMusicUri")
            )
        } ?: SlideshowProjectSpec()

        val checkpoint = json.optJSONObject("checkpoint")?.let { cp ->
            val steps = mutableListOf<String>()
            cp.optJSONArray("completedSteps")?.let { sa ->
                for (i in 0 until sa.length()) steps.add(sa.getString(i))
            }
            BuildCheckpoint(
                workDirPath = cp.optString("workDirPath"),
                completedSteps = steps,
                folderOutputPath = cp.optString("folderOutputPath"),
                isoOutputPath = cp.optString("isoOutputPath"),
                verifyAfterBuild = cp.optBoolean("verifyAfterBuild", true),
                lastUpdatedMs = cp.optLong("lastUpdatedMs", 0L)
            )
        } ?: BuildCheckpoint()

        val trackedAssets = mutableListOf<TrackedAssetRecord>()
        json.optJSONArray("trackedAssets")?.let { aa ->
            for (i in 0 until aa.length()) {
                val o = aa.getJSONObject(i)
                trackedAssets.add(
                    TrackedAssetRecord(
                        id = o.optString("id").ifBlank { java.util.UUID.randomUUID().toString() },
                        kind = runCatching { AssetKind.valueOf(o.optString("kind")) }.getOrDefault(AssetKind.VIDEO),
                        refId = o.optString("refId"),
                        displayName = o.optString("displayName"),
                        sourceUri = o.optString("sourceUri"),
                        cachedPath = o.optString("cachedPath"),
                        sizeBytes = o.optLong("sizeBytes", 0L),
                        addedAtMs = o.optLong("addedAtMs", 0L),
                        lastVerifiedMs = o.optLong("lastVerifiedMs", 0L),
                        status = runCatching { AssetHealthStatus.valueOf(o.optString("status")) }
                            .getOrDefault(AssetHealthStatus.SAF_ONLY)
                    )
                )
            }
        }

        return DvdProject(
            id = json.optString("id"),
            name = json.optString("name", "Untitled_DVD"),
            discLabel = json.optString("discLabel", "DVD_AUTHOR_STUDIO"),
            mode = runCatching { ProjectMode.valueOf(json.optString("mode")) }.getOrDefault(ProjectMode.DVD_VIDEO),
            outputMode = runCatching { BuildOutputMode.valueOf(json.optString("outputMode")) }.getOrDefault(BuildOutputMode.BOTH),
            verifyAfterBuild = json.optBoolean("verifyAfterBuild", true),
            capacityPreset = runCatching { DiscCapacityPreset.valueOf(json.optString("capacityPreset")) }.getOrDefault(DiscCapacityPreset.DVD_5),
            customCapacityBytes = json.optLong("customCapacityBytes", 4_707_319_808L),
            createdAtMs = json.optLong("createdAtMs", System.currentTimeMillis()),
            updatedAtMs = json.optLong("updatedAtMs", System.currentTimeMillis()),
            albumTitle = json.optString("albumTitle"),
            albumArtist = json.optString("albumArtist"),
            hybridVideoTs = json.optBoolean("hybridVideoTs", false),
            dvdaCodec = runCatching { DvdaAudioCodecOption.valueOf(json.optString("dvdaCodec")) }
                .getOrDefault(DvdaAudioCodecOption.LPCM),
            dvdaMlpStereoDownmix = json.optBoolean("dvdaMlpStereoDownmix", true),
            dvdaMlpAutoFallback = json.optBoolean("dvdaMlpAutoFallback", true),
            safWorkspaceDirUri = json.optString("safWorkspaceDirUri"),
            outputFolderUri = json.optString("outputFolderUri"),
            savedFilePath = savedFilePath,
            videoTitles = titles,
            audioTracks = audio,
            chapters = chapters,
            subtitles = subs,
            menuConfig = menuConfig,
            slideshow = slideshow,
            videoDefaults = defaults,
            checkpoint = checkpoint,
            trackedAssets = trackedAssets
        )
    }

    fun settingsToJson(s: VideoConversionSettings): JSONObject = JSONObject().apply {
        put("standard", s.standard.name)
        put("aspectRatio", s.aspectRatio)
        put("resolutionProfile", s.resolutionProfile.name)
        put("videoBitrateKbps", s.videoBitrateKbps)
        put("minBitrateKbps", s.minBitrateKbps)
        put("autoFitBitrate", s.autoFitBitrate)
        put("rateControlMode", s.rateControlMode)
        put("twoPass", s.twoPass)
        put("maxBitrateKbps", s.maxBitrateKbps)
        put("bufsizeKbps", s.bufsizeKbps)
        put("gopSize", s.gopSize)
        put("profileLevel", s.profileLevel)
        put("pixelFormat", s.pixelFormat)
        put("frameRateLabel", s.frameRateLabel)
        put("scanMode", s.scanMode)
        put("scalingMode", s.scalingMode)
        put("fitMode", s.fitMode.name)
        put("deinterlace", s.deinterlace)
        put("pulldown23976", s.pulldown23976)
        put("palSpeedup4Pct", s.palSpeedup4Pct)
        put("preferRemux", s.preferRemux)
        put("cropEnabled", s.cropEnabled)
        put("padEnabled", s.padEnabled)
        put("audioPreset", s.audioPreset)
        put("audioCodec", s.audioCodec)
        put("audioChannelLayout", s.audioChannelLayout)
        put("audioBitrateKbps", s.audioBitrateKbps)
        put("audioSampleRateHz", s.audioSampleRateHz)
        put("audioDelayMs", s.audioDelayMs)
        put("audioNormalize", s.audioNormalize)
        put("audioLanguage", s.audioLanguage)
        put("presetName", s.presetName)
    }

    fun settingsFromJson(o: JSONObject): VideoConversionSettings {
        val rawScaling = o.optString("scalingMode", "Pad (Black Letterbox)")
        val parsedFit = runCatching { VideoFitMode.valueOf(o.optString("fitMode")) }.getOrElse {
            when {
                rawScaling.contains("Cover", ignoreCase = true) || rawScaling.contains("Crop", ignoreCase = true) -> VideoFitMode.COVER
                rawScaling.contains("Stretch", ignoreCase = true) || rawScaling.contains("Scale Max", ignoreCase = true) -> VideoFitMode.STRETCH
                else -> VideoFitMode.PAD
            }
        }
        return VideoConversionSettings(
            standard = runCatching { TvStandard.valueOf(o.optString("standard")) }.getOrDefault(TvStandard.NTSC),
            aspectRatio = o.optString("aspectRatio", "16:9"),
            resolutionProfile = runCatching { ResolutionProfile.valueOf(o.optString("resolutionProfile")) }
                .getOrDefault(ResolutionProfile.FULL_D1),
            videoBitrateKbps = o.optInt("videoBitrateKbps", 4500),
            minBitrateKbps = o.optInt("minBitrateKbps", 0),
            autoFitBitrate = o.optBoolean("autoFitBitrate", true),
            rateControlMode = o.optString("rateControlMode", "VBR"),
            twoPass = o.optBoolean("twoPass", false),
            maxBitrateKbps = o.optInt("maxBitrateKbps", 9000),
            bufsizeKbps = o.optInt("bufsizeKbps", 1835),
            gopSize = o.optInt("gopSize", 15),
            profileLevel = o.optString("profileLevel", "MP@ML"),
            pixelFormat = o.optString("pixelFormat", "yuv420p"),
            frameRateLabel = o.optString("frameRateLabel", "29.97 fps (NTSC)"),
            scanMode = o.optString("scanMode", "Progressive"),
            scalingMode = rawScaling,
            fitMode = parsedFit,
            deinterlace = o.optBoolean("deinterlace", false),
            pulldown23976 = o.optBoolean("pulldown23976", false),
            palSpeedup4Pct = o.optBoolean("palSpeedup4Pct", false),
            preferRemux = o.optBoolean("preferRemux", true),
            cropEnabled = o.optBoolean("cropEnabled", false),
            padEnabled = o.optBoolean("padEnabled", true),
            audioPreset = o.optString("audioPreset", VideoAudioPreset.CUSTOM.name),
            audioCodec = o.optString("audioCodec", "AC-3 (Dolby Digital)"),
            audioChannelLayout = o.optString("audioChannelLayout", "Stereo (2.0)"),
            audioBitrateKbps = o.optInt("audioBitrateKbps", 224),
            audioSampleRateHz = o.optInt("audioSampleRateHz", 48000),
            audioDelayMs = o.optInt("audioDelayMs", 0),
            audioNormalize = o.optBoolean("audioNormalize", true),
            audioLanguage = o.optString("audioLanguage", "en"),
            presetName = o.optString("presetName", "Standard DVD")
        )
    }

    fun subtitleStyleToJson(s: SubtitleStyle): JSONObject = JSONObject().apply {
        put("fontSizeSp", s.fontSizeSp.toDouble())
        put("textColorArgb", s.textColorArgb)
        put("outlineColorArgb", s.outlineColorArgb)
        put("shadowColorArgb", s.shadowColorArgb)
        put("outlineThicknessPx", s.outlineThicknessPx.toDouble())
        put("shadowIntensity", s.shadowIntensity)
        put("backgroundOpacity", s.backgroundOpacity)
        put("bottomMarginPx", s.bottomMarginPx)
        put("horizontalMarginPx", s.horizontalMarginPx)
        put("lineSpacingMultiplier", s.lineSpacingMultiplier.toDouble())
        put("maxLines", s.maxLines)
        put("autoWrap", s.autoWrap)
        put("alignment", s.alignment.name)
        put("position", s.position.name)
        put("bold", s.bold)
        put("italic", s.italic)
        put("customFontId", s.customFontId)
        put("customFontPath", s.customFontPath)
        put("customFontName", s.customFontName)
    }

    fun subtitleStyleFromJson(o: JSONObject): SubtitleStyle = SubtitleStyle(
        fontSizeSp = o.optDouble("fontSizeSp", 26.0).toFloat(),
        textColorArgb = o.optInt("textColorArgb", 0xFFFFFFFF.toInt()),
        outlineColorArgb = o.optInt("outlineColorArgb", 0xFF000000.toInt()),
        shadowColorArgb = o.optInt("shadowColorArgb", 0xFF000000.toInt()),
        outlineThicknessPx = o.optDouble("outlineThicknessPx", 3.0).toFloat(),
        shadowIntensity = o.optInt("shadowIntensity", 0),
        backgroundOpacity = o.optInt("backgroundOpacity", 0),
        bottomMarginPx = o.optInt("bottomMarginPx", 44),
        horizontalMarginPx = o.optInt("horizontalMarginPx", 48),
        lineSpacingMultiplier = o.optDouble("lineSpacingMultiplier", 1.25).toFloat(),
        maxLines = o.optInt("maxLines", 3),
        autoWrap = o.optBoolean("autoWrap", true),
        alignment = runCatching { SubtitleAlign.valueOf(o.optString("alignment")) }.getOrDefault(SubtitleAlign.CENTER),
        position = runCatching { SubtitlePosition.valueOf(o.optString("position")) }.getOrDefault(SubtitlePosition.BOTTOM),
        bold = o.optBoolean("bold", true),
        italic = o.optBoolean("italic", false),
        customFontId = o.optString("customFontId"),
        customFontPath = o.optString("customFontPath"),
        customFontName = o.optString("customFontName")
    )
}
