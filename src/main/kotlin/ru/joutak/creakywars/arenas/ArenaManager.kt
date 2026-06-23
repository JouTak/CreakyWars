package ru.joutak.creakywars.arenas

import org.bukkit.Bukkit
import org.bukkit.Difficulty
import org.bukkit.GameRule
import org.bukkit.World
import org.mvplugins.multiverse.core.MultiverseCore
import org.mvplugins.multiverse.core.MultiverseCoreApi
import org.mvplugins.multiverse.core.world.options.CloneWorldOptions
import org.mvplugins.multiverse.core.world.options.DeleteWorldOptions
import org.mvplugins.multiverse.core.world.options.ImportWorldOptions
import ru.joutak.creakywars.config.AdminConfig
import ru.joutak.creakywars.config.MapConfig
import ru.joutak.creakywars.utils.PluginManager
import ru.joutak.minigames.domain.GameInstanceConfig
import ru.joutak.minigames.managers.MatchmakingManager
import java.io.File

object ArenaManager {
    private val arenas = mutableMapOf<String, Arena>()
    private var nextArenaId = 1
    private lateinit var multiverseCore: MultiverseCore
    private var template: World? = null

    fun init() {
        val mvPlugin = Bukkit.getPluginManager().getPlugin("Multiverse-Core") as? MultiverseCore
        if (mvPlugin == null) {
            PluginManager.getLogger().severe("Multiverse-Core не найден!")
            return
        }
        multiverseCore = mvPlugin
        deleteExistingArenas()

        loadTemplate()
        
    }

    fun loadTemplate() {
        val templateName = AdminConfig.templateWorldName
        template = Bukkit.getWorld(templateName)
        if (template == null) {
            PluginManager.getLogger().warning("Шаблонный мир $templateName не найден! Проверьте admin-config.yml.")
        } else {
            configureWorldRules(template!!)
            PluginManager.getLogger().info("Шаблонный мир '$templateName' успешно загружен/обновлен.")
        }
    }

    fun isArena(world: World): Boolean {
        if (arenas.containsKey(world.name)) return true
        // Ceremony worlds are cloned separately and not registered as arenas.
        if (world.name.startsWith("cw_ceremony_")) return true
        return false
    }

    fun registerArenasToApi() {
        val availableMaps = MapConfig.getAllMapNames()
        val apiConfigs = mutableListOf<GameInstanceConfig>()

        for (mapName in availableMaps) {
            apiConfigs.add(
                GameInstanceConfig(
                    id = mapName,
                    teamCount = AdminConfig.teamsCount,
                    playersPerTeam = AdminConfig.maxPlayers / AdminConfig.teamsCount,
                    meta = mapOf(
                        "mapName" to mapName,
                        "templateWorld" to AdminConfig.templateWorldName
                    )
                )
            )
        }
        MatchmakingManager.loadInstances(apiConfigs)
        PluginManager.getLogger().info("Загружено ${apiConfigs.size} карт в систему матчмейкинга.")
    }

    fun createPhysicalArena(mapConfigName: String): Arena {
        if (template == null) template = Bukkit.getWorld(AdminConfig.templateWorldName)
        val templateWorld = template ?: throw IllegalStateException("Template world not found")

        val arenaId = nextArenaId++
        val worldName = "cw_game_${mapConfigName}_${arenaId}"

        val coreApi = MultiverseCoreApi.get();
        val worldManager = coreApi.worldManager
        val mvTemplateOption = worldManager.getWorld(templateWorld.name)

        if (mvTemplateOption.isEmpty) {
            val importOptions = ImportWorldOptions.worldName(templateWorld.name)
                .environment(templateWorld.environment)
            val importResult = worldManager.importWorld(importOptions)
            importResult.onFailure { failure ->
                throw IllegalStateException("Failed to import template world")
            }
            Thread.sleep(500)
        }

        val mvTemplate = worldManager.getWorld(templateWorld.name).getOrNull()
            ?: throw IllegalStateException("Template world not registered in Multiverse")

        val cloneOptions = CloneWorldOptions.fromTo(mvTemplate, worldName)
            .keepWorldConfig(true)
            .keepGameRule(false)
            .keepWorldBorder(true)
            .saveBukkitWorld(true)

        val cloneResult = worldManager.cloneWorld(cloneOptions)

        cloneResult.onFailure { failure ->
            throw IllegalStateException("Failed to clone world $worldName: ${failure.failureMessage}")
        }

        val world = Bukkit.getWorld(worldName) ?: throw IllegalStateException("World $worldName is null after clone")
        configureWorldRules(world)

        val mapConfig = MapConfig.load(mapConfigName)

        val arena = Arena(arenaId, world, mapConfig)
        arenas[worldName] = arena
        return arena
    }


    /**
     * Clone any multiverse world and apply our default gamerules/border settings.
     * Used for ceremony worlds as well.
     */
    fun cloneWorld(templateWorldName: String, newWorldName: String): World {
        val templateWorld = Bukkit.getWorld(templateWorldName)
            ?: throw IllegalStateException("Template world '$templateWorldName' not found")

        val coreApi = MultiverseCoreApi.get();
        val worldManager = coreApi.worldManager

        val mvTemplateOption = worldManager.getWorld(templateWorld.name)
        if (mvTemplateOption.isEmpty) {
            // Импортируем мир если нужно
            val importOptions = ImportWorldOptions.worldName(templateWorld.name)
                .environment(templateWorld.environment)
            val importResult = worldManager.importWorld(importOptions)
            importResult.onFailure { failure ->
                throw IllegalStateException("Failed to import template world: ${failure.failureMessage}")
            }
            Thread.sleep(500)
        }

        val mvTemplate = worldManager.getWorld(templateWorld.name).getOrNull()
            ?: throw IllegalStateException("Template world not registered in Multiverse")

        val cloneOptions = CloneWorldOptions.fromTo(mvTemplate, newWorldName)
            .keepWorldConfig(true)
            .keepGameRule(false)
            .keepWorldBorder(true)
            .saveBukkitWorld(true)

        val cloneResult = worldManager.cloneWorld(cloneOptions)

        cloneResult.onFailure { failure ->
            throw IllegalStateException("Failed to clone world $newWorldName: ${failure.failureMessage}")
        }

        val world = Bukkit.getWorld(newWorldName)
            ?: throw IllegalStateException("World $newWorldName is null after clone")

        configureWorldRules(world)
        return world
    }

    fun deleteWorldByName(worldName: String) {
        try {
            val coreApi = MultiverseCoreApi.get();
            val worldManager = coreApi.worldManager

            val mvWorldOption = worldManager.getWorld(worldName)

            if (mvWorldOption.isDefined) {
                val deleteOptions = DeleteWorldOptions.world(mvWorldOption.get())
                worldManager.deleteWorld(deleteOptions)
            }
        } catch (_: Exception) {
        }

        try {
            File(Bukkit.getWorldContainer(), worldName).deleteRecursively()
        } catch (_: Exception) {
        }

        arenas.remove(worldName)
    }

    fun deleteArena(arena: Arena) {
        val worldName = arena.worldName
        try {
            val coreApi = MultiverseCoreApi.get();
            val worldManager = coreApi.worldManager

            val mvWorldOption = worldManager.getWorld(worldName)

            if (mvWorldOption.isDefined) {
                val deleteOptions = DeleteWorldOptions.world(mvWorldOption.get())
                worldManager.deleteWorld(deleteOptions)
            }
        }catch (_: Exception) {

        }
        File(Bukkit.getWorldContainer(), worldName).deleteRecursively()
        arenas.remove(worldName)
    }

    fun deleteAllArenas() {
        arenas.values.toList().forEach { deleteArena(it) }
    }

    /**
     * Remove orphaned cloned worlds (cw_game_*) that are NOT currently used by running games.
     * Useful after crashes/reloads, to prevent Multiverse/world-container from accumulating garbage.
     */
    fun cleanupOrphans(activeWorlds: Set<String>): Int {
        if (!::multiverseCore.isInitialized) return 0

        var deleted = 0

        val coreApi = MultiverseCoreApi.get();
        val worldManager = coreApi.worldManager

        val mvWorldsToDelete = worldManager.worlds
            .filter {
                (it.name.startsWith("cw_game_") || it.name.startsWith("cw_ceremony_")) && !activeWorlds.contains(
                    it.name
                )
            }
            .map { it.name }
            .toSet()

        mvWorldsToDelete.forEach { worldName ->
            try {
                val mvWorldOption = worldManager.getWorld(worldName)
                val deleteOptions = DeleteWorldOptions.world(mvWorldOption.get())
                worldManager.deleteWorld(deleteOptions)
                deleted++
            } catch (_: Exception) {
            }

            try {
                File(Bukkit.getWorldContainer(), worldName).deleteRecursively()
            } catch (_: Exception) {
            }
        }

        // Also remove folders without a registered mv-world (rare, but happens after hard crashes)
        val container = Bukkit.getWorldContainer()
        container.listFiles { f ->
            f.isDirectory && (f.name.startsWith("cw_game_") || f.name.startsWith("cw_ceremony_")) && !activeWorlds.contains(
                f.name
            )
        }?.forEach { dir ->
            try {
                if (dir.deleteRecursively()) {
                    deleted++
                }
            } catch (_: Exception) {
            }
        }

        return deleted
    }

    private fun configureWorldRules(world: World) {
        world.difficulty = Difficulty.NORMAL
        world.setSpawnFlags(false, false)
        world.pvp = true
        world.setGameRule(GameRule.DO_DAYLIGHT_CYCLE, false)
        world.setGameRule(GameRule.KEEP_INVENTORY, false)
        world.setGameRule(GameRule.DO_IMMEDIATE_RESPAWN, true)
        world.setGameRule(GameRule.DO_MOB_SPAWNING, false)

        val border = world.worldBorder
        border.size = AdminConfig.worldBorderSize

        // В ваниле у WorldBorder есть урон за пределами границы.
        // У нас это должно быть включено, иначе игроки могут "пересидеть" сужение за границей.
        border.damageBuffer = 0.0
        border.damageAmount = 2.0
    }

    private fun deleteExistingArenas() {
        val coreApi = MultiverseCoreApi.get();
        val worldManager = coreApi.worldManager

        val mvWorldsToDelete = worldManager.worlds
            .filter { it.name.startsWith("cw_game_") || it.name.startsWith("cw_ceremony_") }
            .map { it.name }
            .toSet()

        if (mvWorldsToDelete.isNotEmpty()) {
            PluginManager.getLogger()
                .info("Обнаружено ${mvWorldsToDelete.size} старых игровых арен для удаления через Multiverse...")
        }

        mvWorldsToDelete.forEach { worldName ->
            PluginManager.getLogger().info("Удаление старой арены: $worldName")
            try {
                val mvWorldOption = worldManager.getWorld(worldName)
                val deleteOptions = DeleteWorldOptions.world(mvWorldOption.get())
                worldManager.deleteWorld(deleteOptions)
                PluginManager.getLogger().info("Успешно удалена арена $worldName.")
            } catch (_: Exception) {
                PluginManager.getLogger()
                    .warning("Не удалось удалить мир '${worldName}' через Multiverse-Core. Попытка удалить папку вручную.")
            }

        }

        val worldContainer = Bukkit.getWorldContainer()
        worldContainer.listFiles { f -> f.isDirectory && (f.name.startsWith("cw_game_") || f.name.startsWith("cw_ceremony_")) }
            ?.forEach {
                PluginManager.getLogger().info("Удаление оставшейся папки: ${it.name}")
                it.deleteRecursively()
            }

        PluginManager.getLogger().info("Очистка старых арен завершена. Сброс счетчика ID.")

        nextArenaId = 1
    }
}