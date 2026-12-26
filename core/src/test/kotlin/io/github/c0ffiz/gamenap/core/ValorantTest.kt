package io.github.c0ffiz.gamenap.core

import io.github.c0ffiz.gamenap.core.stores.Page
import io.github.c0ffiz.gamenap.core.stores.Pages
import io.github.c0ffiz.gamenap.core.valorant.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okio.ByteString.Companion.encodeUtf8
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList

private val now = System.currentTimeMillis()
private fun at(hours: Int) = Instant.ofEpochMilli(now + hours * 3_600_000L).toString()
private const val ME = "player-me"

/** Riot's sign-in and player endpoints and valorant-api.com, on one local server. */
private class FakeRiot : Dispatcher() {
    val requests = CopyOnWriteArrayList<String>()
    @Volatile var cookies = "ssid=one"
    @Volatile var tokens = 0
    @Volatile var seconds = 7200
    @Volatile var night = false
    val wallet = java.util.concurrent.ConcurrentHashMap(mapOf(ValorantEngine.VP to 3000, ValorantEngine.RP to 85, ValorantEngine.KC to 6200))
    val bought = CopyOnWriteArrayList<String>()
    val orders = CopyOnWriteArrayList<String>()
    /** How the store answers an order: ok, refused, lost (it goes through but the answer doesn't arrive), down (nothing happens, no answer). */
    @Volatile var orderGoes = "ok"
    private val prices = mapOf("a-l1" to (ValorantEngine.VP to 2475), "bud-l1" to (ValorantEngine.KC to 3500), "night-k" to (ValorantEngine.VP to 3465))

    private fun order(body: String): MockResponse {
        val offer = json.parseToJsonElement(body).str("OfferID")!!
        orders += offer
        assertEquals(36, json.parseToJsonElement(body).str("XID")!!.length)
        // as Riot did on 2026-12-25: an accessory without its price is accepted and then fails
        val price = json.parseToJsonElement(body).obj("PurchasePrice")
        if (offer == "bud-l1" && price != obj(ValorantEngine.KC to 3500)) return MockResponse(body = """{"OrderID":"bad","Status":"ACCEPTED"}""")
        if (offer != "bud-l1") assertNull("only accessories say the price", price)
        val lost = MockResponse.Builder().onResponseStart(mockwebserver3.SocketEffect.ShutdownConnection).build()
        if (orderGoes == "refused") return MockResponse(code = 400, body = """{"errorCode":"INSUFFICIENT_FUNDS"}""")
        if (orderGoes == "down") return lost
        val (currency, cost) = prices.getValue(offer)
        wallet[currency] = wallet.getValue(currency) - cost
        bought += if (offer == "night-k") "k-l1" else offer
        return if (orderGoes == "lost") lost else MockResponse(body = """{"OrderID":"o1","Status":"ACCEPTED"}""")
    }
    /** Riot's own document, with fields nobody told us about. */
    @Volatile var loadout: JsonObject = obj(
        "Subject" to ME, "Version" to 7, "Guns" to listOf(
            obj("ID" to "vandal-gun", "SkinID" to "std", "SkinLevelID" to "std-l1", "ChromaID" to "std-c1", "CharmInstanceID" to "copy-1", "CharmID" to "bud", "CharmLevelID" to "bud-l1", "Attachments" to emptyList<String>(), "Mastery" to 3),
            obj("ID" to "ghost", "SkinID" to "gstd", "SkinLevelID" to "gstd-l1", "ChromaID" to "gstd-c1", "Attachments" to emptyList<String>()),
            obj("ID" to "knife", "SkinID" to "x", "SkinLevelID" to "x-l1", "ChromaID" to "x-c1", "Attachments" to emptyList<String>()),
        ),
        "ActiveExpressions" to listOf(obj("TypeID" to Arsenal.SPRAY, "AssetID" to "spr-1"), obj("TypeID" to Arsenal.SPRAY, "AssetID" to "spr-1")),
        "Identity" to obj("PlayerCardID" to "card-1", "PlayerTitleID" to "title-0", "AccountLevel" to 0, "HideAccountLevel" to true), "Incognito" to true, "AgentStuff" to obj("new" to 1),
    )
    @Volatile var penalties: List<JsonObject> = emptyList()
    fun penalty(id: String, effect: String, hours: Int?, games: Int = 0) = obj("ID" to id, "Expiry" to (hours?.let(::at) ?: "0001-01-01T00:00:00Z"), "GamesRemaining" to games, "InfractionID" to "why-$id", "WarningEffect" to null, effect to obj("Reason" to "secret"))
    val deleted = CopyOnWriteArrayList<String>()
    /** The game on the computer: "" (closed), MENUS, PREGAME, INGAME. */
    @Volatile var loop = ""
    @Volatile var searching = false
    /** Riot still tells of the session of a game that was closed. */
    @Volatile var staleSession = false
    val party = CopyOnWriteArrayList<String>()
    val worn = CopyOnWriteArrayList<JsonObject>()
    /** What Riot does with a new loadout: ok, ignored (200, but nothing changes), refused. */
    @Volatile var wearing = "ok"
    private fun wear(body: String): MockResponse {
        val wanted = json.parseToJsonElement(body) as JsonObject
        worn += wanted
        if (wearing == "refused") return MockResponse(code = 400, body = """{"errorCode":"INVALID_LOADOUT"}""")
        if (wearing == "ok") loadout = JsonObject(wanted + obj("Version" to loadout.int("Version")!! + 1))
        return MockResponse(body = loadout.toString())
    }
    private val items = mapOf(Arsenal.CHROMA to listOf("b-c2"), Arsenal.SPRAY to listOf("spr-1", "spr-2"), Arsenal.CARD to listOf("card-1", "card-2"), Arsenal.TITLE to listOf("title-0", "title-1")) // no answer about flex
    /** The player's settings, in the shape the real ones had on 2026-12-26. */
    @Volatile var asGame = 0
    @Volatile var gameLogin = true
    @Volatile var keepsAims = true
    @Volatile var saves = 0
    @Volatile var reads = 0
    /** In seconds since 1970, as Riot says it. */
    @Volatile var modified = 1_798_000_000L
    @Volatile var oldPass = false
    @Volatile var saysWhen = ""
    /** "" (accepts), "500" or "cut" (saves, but the answer never arrives). */
    @Volatile var putFails = ""
    fun aim(name: String, outline: Boolean = true): JsonObject {
        fun color(r: Int, g: Int, b: Int) = obj("b" to b, "g" to g, "r" to r, "a" to 255)
        fun line(length: Int, offset: Int, opacity: Double, moving: Boolean) = obj("lineThickness" to 2, "lineLength" to length, "lineLengthVertical" to length, "lineOffset" to offset, "bAllowVertScaling" to false, "bShowMovementError" to moving, "bShowShootingError" to true, "bShowMinError" to true, "opacity" to opacity, "bShowLines" to true, "firingErrorScale" to 1, "movementErrorScale" to 1)
        val main = obj("color" to color(0, 255, 255), "colorCustom" to color(1, 2, 3), "bUseCustomColor" to false, "bHasOutline" to outline, "outlineThickness" to 1, "outlineColor" to color(0, 0, 0), "outlineOpacity" to 0.5, "centerDotSize" to 2, "centerDotOpacity" to 1, "bDisplayCenterDot" to false, "bFadeCrosshairWithFiringError" to true, "bShowSpectatedPlayerCrosshair" to true, "bHideCrosshair" to false, "bFixMinErrorAcrossWeapons" to false, "innerLines" to line(6, 3, 0.800000011920929, false), "outerLines" to line(2, 10, 0.3499999940395355, true))
        return obj("primary" to main, "aDS" to main, "focusMode" to main, "sniper" to obj("centerDotColor" to color(255, 0, 0), "centerDotColorCustom" to color(255, 0, 0), "centerDotSize" to 1, "centerDotOpacity" to 0.75, "bDisplayCenterDot" to true, "bUseCustomCenterDotColor" to false), "bUsePrimaryCrosshairForADS" to true, "bUsePrimaryCrosshairForFocusMode" to true, "bUseCustomCrosshairOnAllPrimary" to false, "bUseAdvancedOptions" to false, "bScaleToResolution" to false, "profileName" to name)
    }
    fun aims(vararg names: String) = obj("currentProfile" to 1, "profiles" to names.map { aim(it) })
    @Volatile var game = settingsWith(aims("Main", "Ranked"))
    fun settingsWith(aims: JsonObject) = obj(
        "actionMappings" to listOf(obj("name" to "Jump", "key" to "SpaceBar", "bindIndex" to 0)), "axisMappings" to emptyList<Any>(), "boolSettings" to listOf(obj("settingEnum" to "EAresBoolSettingName::ShowBlood", "value" to false)),
        "floatSettings" to listOf(obj("settingEnum" to "EAresFloatSettingName::MouseSensitivity", "value" to 0.23100000619888306)), "intSettings" to emptyList<Any>(), "roamingSetttingsVersion" to 13, "settingsProfileData" to emptyList<Any>(), "settingsProfiles" to listOf("Default"),
        "stringSettings" to listOf(obj("settingEnum" to "EAresStringSettingName::CrosshairColor", "value" to "(R=0,G=255,B=255,A=255)"), obj("settingEnum" to "EAresStringSettingName::SavedCrosshairProfileData", "value" to aims.toString()), obj("settingEnum" to "EAresStringSettingName::VoiceDevice", "value" to "Fone \"é\" ❤")),
    )
    val chat = FakeChat()
    val server = MockWebServer().apply { dispatcher = this@FakeRiot; start() }
    private val url = server.url("/").toString().trimEnd('/')
    val endpoints = RiotEndpoints(url, url, "$url/geo", "$url/catalog", { "$url/$it" }, { "$url/$it" }) { server, port -> chatServer = "$server:$port"; java.net.Socket(java.net.InetAddress.getLoopbackAddress(), chat.port) }
    /** The token that asked for more permissions. */
    @Volatile private var wider = ""

    private fun list(vararg items: JsonObject) = MockResponse(body = obj("data" to items.toList()).toString())
    private fun skin(id: String, tier: String?, path: String = "Guns/$id") = obj(
        "uuid" to id, "displayName" to "Skin $id", "contentTierUuid" to tier, "assetPath" to path, "displayIcon" to "https://x/$id.png",
        "chromas" to listOf(obj("uuid" to "$id-c1", "displayName" to "Skin $id", "fullRender" to "https://x/$id-full.png"), obj("uuid" to "$id-c2", "displayName" to "Red", "swatch" to "https://x/$id-red.png")),
        "levels" to listOf(obj("uuid" to "$id-l1", "displayName" to "Skin $id"), obj("uuid" to "$id-l2", "displayName" to "Level 2", "levelItem" to "EEquippableSkinLevelItem::VFX")),
    )
    private fun offer(item: String, cost: Int, currency: String = ValorantEngine.VP) = obj("OfferID" to item, "Cost" to obj(currency to cost), "Rewards" to listOf(obj("ItemID" to item, "Quantity" to 1)))
    private fun player(id: String, team: String, agent: String, kills: Int, party: String = id) = obj("partyId" to party, "subject" to id, "teamId" to team, "characterId" to agent, "competitiveTier" to 16, "stats" to obj("score" to kills * 200, "kills" to kills, "deaths" to 10, "assists" to 3))
    private fun kill(round: Int, at: Int, killer: String, victim: String, with: String, type: String = "Weapon") = obj("round" to round, "roundTime" to at, "killer" to killer, "victim" to victim, "victimLocation" to obj("x" to 1000, "y" to 2000),
        "playerLocations" to listOf(obj("subject" to ME, "location" to obj("x" to 0, "y" to 0))), "finishingDamage" to obj("damageType" to type, "damageItem" to with))
    private fun match(id: String, hoursAgo: Int) = obj(
        "matchInfo" to obj("matchId" to id, "queueID" to "competitive", "mapId" to "/Game/Maps/Ascent/Ascent", "gameStartMillis" to now - hoursAgo * 3_600_000L, "gameLengthMillis" to 2_280_000),
        "players" to listOf(player(ME, "Blue", "AGENT-1", 20, "duo"), player("friend", "Blue", "agent-2", 12, "duo"), player("rival", "Red", "agent-1", 25)),
        "teams" to listOf(obj("teamId" to "Red", "won" to false, "roundsWon" to 1), obj("teamId" to "Blue", "won" to true, "roundsWon" to 3)),
        "roundResults" to listOf("Blue", "Red", "Blue", "Blue").mapIndexed { n, it ->
            obj("winningTeam" to it, "roundResultCode" to if (n == 1) "Detonate" else "Elimination", "plantSite" to if (n == 1) "A" else "", "roundCeremony" to if (n == 0) "CeremonyClutch" else "CeremonyDefault", "bombPlanter" to if (n == 1) "rival" else null, "plantRoundTime" to 30_000, "plantLocation" to obj("x" to 1000, "y" to 2000),
                "playerStats" to listOf(obj("subject" to ME, "economy" to obj("loadoutValue" to 3900, "spent" to 2900, "remaining" to 100, "weapon" to "VANDAL"), "damage" to listOf(obj("headshots" to 1, "bodyshots" to 2, "legshots" to 1, "damage" to 150))), obj("subject" to "rival", "economy" to obj("loadoutValue" to 800))))
        },
        "kills" to listOf(kill(0, 9_000, ME, "rival", "VANDAL-GUN"), kill(1, 40_000, "", ME, "", "Bomb"), kill(1, 5_000, "rival", "friend", "VANDAL-GUN"), kill(2, 7_000, ME, "rival", "Ultimate", "Ability")),
    )

    @Volatile var chatServer = ""
    val glzPaths = CopyOnWriteArrayList<String>()
    private fun glz(method: String, path: String, body: String): MockResponse {
        glzPaths += path
        fun identity(level: Int, hidden: Boolean) = obj("PlayerCardID" to "x", "AccountLevel" to level, "Incognito" to hidden, "HideAccountLevel" to hidden)
        fun one(id: String, team: String, hidden: Boolean, agent: String = "AGENT-1") = obj("Subject" to id, "TeamID" to team, "CharacterID" to agent, "CharacterSelectionState" to "locked", "PlayerIdentity" to identity(99, hidden))
        fun json(vararg of: Pair<String, Any?>) = MockResponse(body = obj(*of).toString())
        val none = MockResponse(code = 404, body = """{"errorCode":"RESOURCE_NOT_FOUND"}""")
        return when {
            staleSession && path.startsWith("/session/") -> json("subject" to ME, "cxnState" to "DISCONNECTED", "loopState" to "MENUS")
            loop.isEmpty() -> none
            path == "/session/v1/sessions/$ME" -> json("subject" to ME, "loopState" to loop)
            path == "/parties/v1/players/$ME" -> json("CurrentPartyID" to "party-1")
            path == "/parties/v1/parties/party-1" -> json(
                "ID" to "party-1", "State" to if (searching) "MATCHMAKING" else "DEFAULT", "Accessibility" to "CLOSED", "InviteCode" to "ABC123", "QueueEntryTime" to "2023-11-14T22:13:20Z", "EligibleQueues" to listOf("competitive", "unrated"), "MatchmakingData" to obj("QueueID" to "competitive"),
                "Members" to listOf(obj("Subject" to ME, "IsOwner" to true, "IsReady" to true, "CompetitiveTier" to 20, "PlayerIdentity" to identity(214, false)), obj("Subject" to "mate", "IsReady" to true, "CompetitiveTier" to 20, "PlayerIdentity" to identity(50, true))),
            )
            method != "GET" && path.startsWith("/parties/v1/") -> { party += "$method ${path.removePrefix("/parties/v1/parties/party-1").removePrefix("/parties/v1/players/")} $body"; if ("matchmaking" in path) searching = path.endsWith("join"); json("ID" to "party-1") }
            path == "/pregame/v1/players/$ME" && loop == "PREGAME" -> json("MatchID" to "live-1")
            path == "/pregame/v1/matches/live-1" -> json(
                "ID" to "live-1", "MapID" to "/Game/Maps/Ascent/Ascent", "Mode" to "/Game/GameModes/Bomb/BombGameMode.BombGameMode_C", "QueueID" to "competitive", "GamePodID" to "aresriot.aws-rclusterprod-sae1-1.br-gp-saopaulo-1", "PhaseTimeRemainingNS" to 60_000_000_000L, "EnemyTeamSize" to 5, "EnemyTeamLockCount" to 2,
                "AllyTeam" to obj("TeamID" to "Red", "Players" to listOf(one(ME, "Red", false), one("mate", "Red", true), one("stranger", "Red", true))),
            )
            path == "/core-game/v1/players/$ME" && loop == "INGAME" -> json("MatchID" to "live-1")
            path == "/core-game/v1/matches/live-1" -> json("MatchID" to "live-1", "MapID" to "/Game/Maps/Ascent/Ascent", "ModeID" to "/Game/GameModes/Bomb/BombGameMode.BombGameMode_C", "MatchmakingData" to obj("QueueID" to "competitive"), "Players" to listOf(one(ME, "Red", false), one("mate", "Red", true), one("stranger", "Red", true), one("rival", "Blue", false)))
            path == "/core-game/v1/matches/live-1/loadouts" -> json("Loadouts" to listOf(obj("CharacterID" to "agent-1", "Loadout" to obj("Subject" to "rival", "Items" to obj("vandal-gun" to obj("Sockets" to obj("bcef87d6-209b-46c6-8b19-fbe40bd95abc" to obj("Item" to obj("ID" to "a")))))))))
            else -> none
        }
    }

    override fun dispatch(request: RecordedRequest): MockResponse {
        val path = request.url.encodedPath
        requests += "${request.method} $path"
        val authorization = request.headers["Authorization"].orEmpty()
        return when {
            path == "/authorize" -> {
                assertEquals(cookies, request.headers["Cookie"])
                if (request.url.queryParameter("client_id") == "riot-client") {
                    asGame++
                    return MockResponse.Builder().code(303).addHeader("Location", if (gameLogin) "http://localhost/redirect#access_token=game${asGame.takeIf { it > 1 } ?: ""}&id_token=id&expires_in=3600" else "https://authenticate.riotgames.com/login?client_id=riot-client").build()
                }
                if ("lol_region" in request.url.queryParameter("scope").orEmpty()) {
                    wider = "wide"
                    return MockResponse.Builder().code(303).addHeader("Location", "https://playvalorant.com/opt_in#access_token=wide&id_token=id&expires_in=3600").build()
                }
                cookies = "ssid=${++tokens}"
                MockResponse.Builder().code(303).addHeader("Location", "https://playvalorant.com/opt_in#access_token=token-$tokens&id_token=id&expires_in=3600").addHeader("Set-Cookie", "$cookies; Path=/; Secure").build()
            }
            path == "/api/token/v1" -> MockResponse(body = """{"entitlements_token":"ent"}""")
            path == "/userinfo" && authorization == "Bearer wide" -> MockResponse(body = """{"sub":"$ME","ban":{"restrictions":[{"type":"TIME_BAN","reason":"secret"}]}}""")
            path == "/userinfo" -> MockResponse(body = """{"sub":"$ME","acct":{"game_name":"Coelho","tag_line":"BR1"}}""")
            path == "/geo/pas/v1/product/valorant" -> MockResponse(body = """{"affinities":{"live":"br","pbe":"pbe"}}""")
            path == "/catalog/version" -> MockResponse(body = """{"data":{"riotClientVersion":"release-13.11"}}""")
            path == "/catalog/contenttiers" -> list(obj("uuid" to "sel", "devName" to "Select", "rank" to 0, "highlightColor" to "5a9fe233"), obj("uuid" to "ult", "devName" to "Ultra", "rank" to 4, "highlightColor" to "fad66333"))
            path == "/catalog/weapons" -> list(
                obj("uuid" to "vandal-gun", "displayName" to "Vandal", "category" to "EEquippableCategory::Rifle", "defaultSkinUuid" to "std", "shopData" to obj("cost" to 2900), "skins" to listOf(skin("std", null), skin("a", "ult"), skin("b", "sel"), skin("fav", null, "Guns/Rifles/AK/Random/AK_Random"))),
                obj("uuid" to "ghost", "displayName" to "Ghost", "category" to "EEquippableCategory::Sidearm", "defaultSkinUuid" to "gstd", "skins" to listOf(skin("gstd", null))),
                obj("uuid" to "knife", "displayName" to "Melee", "category" to "EEquippableCategory::Melee", "defaultSkinUuid" to "x", "skins" to listOf(skin("x", null), skin("k", "ult"))),
            )
            path == "/catalog/buddies" -> list(obj("uuid" to "bud", "displayName" to "Buddy", "levels" to listOf(obj("uuid" to "bud-l1", "displayIcon" to "https://x/b.png"))))
            path == "/catalog/sprays" -> list(obj("uuid" to "spr-1", "displayName" to "Spray 1"), obj("uuid" to "spr-2", "displayName" to "Spray 2", "displayIcon" to "https://x/s2.png", "animationGif" to "https://x/s2.gif"))
            path == "/catalog/playercards" -> list(obj("uuid" to "card-1", "displayName" to "Card 1", "wideArt" to "https://x/wide.png"), obj("uuid" to "card-2", "displayName" to "Card 2"), obj("uuid" to "card-3", "displayName" to "Card 3", "smallArt" to "https://x/c3.png"))
            path == "/catalog/playertitles" -> list(obj("uuid" to "title-0", "displayName" to null, "titleText" to null), obj("uuid" to "title-1", "displayName" to "Title 1", "titleText" to "Clutch"))
            path == "/catalog/seasons" -> list(obj("uuid" to "act", "displayName" to "ATO VI", "title" to "2026 // ATO VI", "startTime" to at(-100), "endTime" to at(300)), obj("uuid" to "old", "displayName" to "ATO I", "startTime" to "2021-01-01T00:00:00Z", "endTime" to "2021-03-01T00:00:00Z"))
            path == "/catalog/competitivetiers" -> list(obj("tiers" to listOf(16 to "PLATINA 2", 24 to "IMORTAL 1").map { (n, name) -> obj("tier" to n, "tierName" to name, "color" to "59a9b6ff", "largeIcon" to "https://x/$n.png") }))
            path == "/catalog/maps" -> list(obj("uuid" to "asc", "displayName" to "Ascent", "mapUrl" to "/Game/Maps/Ascent/Ascent", "displayIcon" to "https://x/mini.png", "tacticalDescription" to "A/B Sites", "callouts" to listOf(obj("superRegionName" to "A", "regionName" to "Tree", "location" to obj("x" to 1000.5, "y" to 2000.25))), "xMultiplier" to 0.0001, "yMultiplier" to -0.0001, "xScalarToAdd" to 0.5, "yScalarToAdd" to 0.6))
            path == "/catalog/agents" -> list(obj("uuid" to "agent-1", "displayName" to "Jett"), obj("uuid" to "agent-2", "displayName" to "Omen"))
            path == "/catalog/contracts" -> list(obj("uuid" to "bp", "displayName" to "Passe VI", "content" to obj("relationType" to "Season", "relationUuid" to "act", "chapters" to listOf(obj("levels" to listOf(
                obj("xp" to 0, "reward" to obj("type" to "EquippableSkinLevel", "uuid" to "b-l1")), obj("xp" to 2000, "reward" to obj("type" to "EquippableCharmLevel", "uuid" to "bud-l1")))),
                obj("isEpilogue" to true, "levels" to listOf(obj("xp" to 9000, "reward" to obj("type" to "Currency", "uuid" to "x"))))))),
                obj("uuid" to "ev", "displayName" to "Passe Arcano", "content" to obj("relationType" to "Event", "relationUuid" to "party", "chapters" to listOf(obj("levels" to listOf(obj("xp" to 4000, "reward" to obj("type" to "Title", "uuid" to "title-1")), obj("xp" to 4500, "reward" to obj("type" to "PlayerCard", "uuid" to "card-2"))))))),
                obj("uuid" to "gone", "displayName" to "Old", "content" to obj("relationType" to "Event", "relationUuid" to "past", "chapters" to emptyList<Any>())))
            path == "/catalog/events" -> list(obj("uuid" to "party", "startTime" to at(-5), "endTime" to at(50)), obj("uuid" to "past", "startTime" to at(-90), "endTime" to at(-50)))
            path == "/catalog/missions" -> list(obj("uuid" to "mis", "title" to "Cause dano", "type" to "EAresMissionType::Weekly", "xpGrant" to 16200, "progressToComplete" to 8000))
            path == "/player-preferences-usw2.pp.sgp.pvp.net/playerPref/v3/getPreference/Ares.PlayerSettings" && authorization == "Bearer game${asGame.takeIf { it > 1 } ?: ""}" -> { reads++; if (oldPass) { oldPass = false; MockResponse(code = 401, body = "{}") } else MockResponse(body = obj("type" to "Ares.PlayerSettings", "data" to GameSettings.close(game), "modified" to when (saysWhen) { "text" -> Instant.ofEpochSecond(modified).toString(); "nothing" -> 0; else -> modified }).toString()) }
            path == "/player-preferences-usw2.pp.sgp.pvp.net/playerPref/v3/savePreference" && authorization.startsWith("Bearer game") && request.method == "PUT" -> {
                val sent = json.parseToJsonElement(request.body!!.utf8()); assertEquals("Ares.PlayerSettings", sent.str("type"))
                saves++; if (keepsAims) { game = GameSettings.open(sent.str("data")!!); modified++ }
                if (putFails == "cut") MockResponse.Builder().onResponseStart(mockwebserver3.SocketEffect.CloseSocket()).build() else MockResponse(code = putFails.toIntOrNull() ?: 200, body = """{"data":"ok"}""")
            }
            path == "/player-preferences-usw2.pp.sgp.pvp.net/playerPref/v3/getPreference/Ares.PlayerSettings" -> if (authorization == "Bearer wide" && wider == "wide") MockResponse(body = "{\"data\":\"secret...\"}".take(20)) else MockResponse(code = 403, body = "denied")
            path.startsWith("/catalog/") -> MockResponse(body = """{"data":[]}""")
            authorization != "Bearer token-$tokens" -> MockResponse(code = 400, body = """{"httpStatus":400,"errorCode":"BAD_CLAIMS"}""")
            path == "/geo/pas/v1/service/chat" -> if (authorization == "Bearer token-1") MockResponse(body = PAS) else MockResponse(code = 401)
            request.headers["X-Riot-Entitlements-JWT"] != "ent" || request.headers["X-Riot-ClientVersion"] != "release-13.11" -> MockResponse(code = 403)
            path == "/na/store/v3/storefront/$ME" -> MockResponse(body = obj(
                "SkinsPanelLayout" to obj("SingleItemOffersRemainingDurationInSeconds" to seconds, "SingleItemStoreOffers" to listOf(offer("a-l1", 2475), offer("b-l1", 875))),
                "AccessoryStore" to obj("AccessoryStoreRemainingDurationInSeconds" to 90000, "AccessoryStoreOffers" to listOf(obj("Offer" to offer("bud-l1", 3500, ValorantEngine.KC)))),
                "FeaturedBundle" to obj("Bundles" to listOf(obj("DataAssetID" to "bun", "DurationRemainingInSeconds" to 5000, "TotalBaseCost" to obj(ValorantEngine.VP to 9000), "TotalDiscountedCost" to obj(ValorantEngine.VP to 7100), "Items" to listOf(obj("Item" to obj("ItemID" to "k-l1"), "BasePrice" to 4950, "DiscountedPrice" to 3300, "CurrencyID" to ValorantEngine.VP))))),
                "BonusStore" to if (night) obj("BonusStoreRemainingDurationInSeconds" to 600000, "BonusStoreOffers" to listOf(obj("BonusOfferID" to "night-k", "Offer" to offer("k-l1", 4950), "DiscountPercent" to 30, "DiscountCosts" to obj(ValorantEngine.VP to 3465)))) else null,
            ).toString())
            path == "/usw2.pp.sgp.pvp.net/mailbox/v1/$ME/product/valorant" -> MockResponse(body = if ("mail-1" in deleted) "[]" else toJson(listOf(obj("mailId" to "mail-1", "message" to """{"product":"valorant","category":"COMMS_ABUSE_TEXT","offenderRiotId":"Somebody#1"}""", "tags" to listOf("ga-reporter-feedback-notification"), "state" to "NEW", "createdAt" to now))).toString())
            path.startsWith("/usw2.pp.sgp.pvp.net/mailbox/v1/$ME/mail/") && request.method == "DELETE" -> { deleted += path.substringAfterLast('/'); MockResponse(code = 204) }
            path.startsWith("/glz-br-1.na.a.pvp.net/") -> glz(request.method.orEmpty(), path.removePrefix("/glz-br-1.na.a.pvp.net"), request.body?.utf8().orEmpty())
            path == "/clientconfig.rpg.riotgames.com/api/v1/config/player" -> MockResponse(body = """{"chat.affinities":{"br1":"br.chat.si.riotgames.com"},"chat.affinity_domains":{"br1":"br1"},"chat.port":5223}""")
            path == "/na/restrictions/v3/penalties" -> MockResponse(body = obj("Subject" to ME, "Penalties" to penalties, "Infractions" to penalties.map { obj("ID" to it.str("InfractionID"), "Name" to "QUEUE_DODGE") }, "Version" to 1).toString())
            path == "/na/store/v1/wallet/$ME" -> MockResponse(body = obj("Balances" to wallet).toString())
            path == "/na/store/v1/order/" -> order(request.body!!.utf8())
            path == "/na/store/v1/order/bad" -> MockResponse(body = """{"OrderID":"bad","Status":"FAILED"}""")
            path == "/na/store/v1/order/o1" -> MockResponse(body = """{"OrderID":"o1","Status":"COMPLETE"}""")
            path == "/na/personalization/v3/players/$ME/playerloadout" -> if (request.method == "PUT") wear(request.body!!.utf8()) else MockResponse(body = loadout.toString())
            path == "/na/store/v1/entitlements/$ME/${Arsenal.BUDDY}" -> MockResponse(body = obj("Entitlements" to listOf("copy-1", "copy-2").map { obj("ItemID" to "bud-l1", "InstanceID" to it) }).toString())
            path.startsWith("/na/store/v1/entitlements/$ME/") && path.substringAfterLast('/') in items -> MockResponse(body = obj("Entitlements" to items.getValue(path.substringAfterLast('/')).map { obj("ItemID" to it) }).toString())
            path == "/na/account-xp/v1/players/$ME" -> MockResponse(body = """{"Progress":{"Level":214}}""")
            path == "/na/mmr/v1/players/$ME" -> MockResponse(body = obj("LatestCompetitiveUpdate" to obj("SeasonID" to "act", "TierAfterUpdate" to 16, "RankedRatingAfterUpdate" to 63),
                "QueueSkills" to obj("competitive" to obj("SeasonalInfoBySeasonID" to obj("act" to obj("NumberOfWins" to 31, "NumberOfGames" to 58, "WinsByTier" to obj("16" to 9)), "old" to obj("WinsByTier" to obj("21" to 2)))))).toString())
            path == "/na/mmr/v1/players/$ME/competitiveupdates" -> MockResponse(body = obj("Matches" to listOf(obj("MatchID" to "m1", "TierAfterUpdate" to 16, "RankedRatingAfterUpdate" to 63, "RankedRatingEarned" to 21), obj("MatchID" to "m0", "TierAfterUpdate" to 16, "RankedRatingAfterUpdate" to 42, "RankedRatingEarned" to -12), obj("MatchID" to "lost", "MapID" to "/Game/Maps/Ascent/Ascent", "MatchStartTime" to now - 900 * 3_600_000L, "TierAfterUpdate" to 16, "RankedRatingAfterUpdate" to 54, "RankedRatingEarned" to 9))).toString())
            path == "/na/mmr/v1/leaderboards/affinity/br/queue/competitive/season/act" -> MockResponse(body = obj("totalPlayers" to 9, "Players" to listOf(
                obj("puuid" to "top-1", "gameName" to "Best", "tagLine" to "1", "leaderboardRank" to 1, "rankedRating" to 900, "numberOfWins" to 80, "competitiveTier" to 24, "IsAnonymized" to false),
                obj("puuid" to "secret-2", "gameName" to "Secret", "tagLine" to "2", "leaderboardRank" to 2, "rankedRating" to 800, "competitiveTier" to 24, "IsAnonymized" to true))).toString())
            path == "/na/mmr/v1/players/rival" -> MockResponse(body = obj("LatestCompetitiveUpdate" to obj("SeasonID" to "act", "TierAfterUpdate" to 24, "RankedRatingAfterUpdate" to 12), "QueueSkills" to obj("competitive" to obj("SeasonalInfoBySeasonID" to obj("act" to obj("NumberOfWins" to 5, "NumberOfGames" to 9, "WinsByTier" to obj("24" to 5)))))).toString())
            path == "/na/mmr/v1/players/rival/competitiveupdates" -> MockResponse(body = obj("Matches" to listOf(obj("MatchID" to "r1", "MapID" to "/Game/Maps/Ascent/Ascent", "MatchStartTime" to now, "TierAfterUpdate" to 24, "RankedRatingAfterUpdate" to 12, "RankedRatingEarned" to 18))).toString())
            path == "/na/match-history/v1/history/$ME" -> when (request.url.queryParameter("startIndex")) {
                "0" -> MockResponse(body = obj("History" to listOf(obj("MatchID" to "m1"), obj("MatchID" to "broken"))).toString())
                "20" -> MockResponse(body = obj("History" to listOf(obj("MatchID" to "older"))).toString())
                else -> MockResponse(code = 400)
            }
            path == "/na/match-details/v1/matches/m1" -> MockResponse(body = match("m1", 1).toString())
            path == "/na/match-details/v1/matches/older" -> MockResponse(body = match("older", 500).toString())
            path == "/na/match-details/v1/matches/m0" -> MockResponse(body = match("m0", 90).toString())
            path == "/na/name-service/v2/players" -> MockResponse(body = JsonArray(listOf(obj("Subject" to ME, "GameName" to "Coelho", "TagLine" to "BR1"), obj("Subject" to "rival", "GameName" to "Rival", "TagLine" to "X"), obj("Subject" to "friend", "GameName" to "", "TagLine" to ""), obj("Subject" to "mate", "GameName" to "Friend", "TagLine" to "Y"))).toString())
            path == "/na/contracts/v1/contracts/$ME" -> MockResponse(body = obj("Contracts" to listOf(obj("ContractDefinitionID" to "bp", "ProgressionLevelReached" to 1, "ProgressionTowardsNextLevel" to 500), obj("ContractDefinitionID" to "ev", "ProgressionLevelReached" to 1, "ProgressionTowardsNextLevel" to 900)), "Missions" to listOf(obj("ID" to "mis", "Objectives" to obj("o" to 5200), "Complete" to false, "ExpirationTime" to at(60)))).toString())
            path == "/na/store/v1/entitlements/$ME/e7c63390-eda7-46e0-bb7a-a6abdacd2433" -> MockResponse(body = obj("Entitlements" to (listOf("b-l1", "b-l2", "x") + (if (night) emptyList() else listOf("k-l1")) + bought).map { obj("ItemID" to it) }).toString())
            else -> MockResponse(code = 404, body = "{}")
        }
    }
}

/** What Riot answers when asked where the chat lives: a signed token that says `{"affinity":"br1"}`. */
private val PAS = "h." + """{"affinity":"br1"}""".encodeUtf8().base64Url().trimEnd('=') + ".s"

/** Riot's chat server: speaks in pieces that break anywhere, as the real one does. */
private class FakeChat : AutoCloseable {
    private val server = java.net.ServerSocket(0, 5, java.net.InetAddress.getLoopbackAddress())
    val port get() = server.localPort
    val heard = CopyOnWriteArrayList<String>()
    @Volatile private var line: java.net.Socket? = null
    @Volatile var visits = 0
    fun say(text: String) { val out = line!!.getOutputStream(); for (piece in text.toByteArray().toList().chunked(7)) { out.write(piece.toByteArray()); out.flush() } }
    fun drop() { line?.close() }
    override fun close() { server.close(); drop() }

    init {
        kotlin.concurrent.thread(isDaemon = true) {
            runCatching {
                while (true) {
                    val socket = server.accept(); line = socket; visits++
                    kotlin.concurrent.thread(isDaemon = true) { runCatching { talk(socket) } }
                }
            }
        }
    }

    private fun talk(socket: java.net.Socket) {
        val bytes = ByteArray(8192)
        while (true) {
            val n = socket.getInputStream().read(bytes); if (n < 0) return
            val text = String(bytes, 0, n); heard += text
            val id = Regex("""<iq id="(\w+)"""").find(text)?.groupValues?.get(1)
            when {
                "<stream:stream" in text -> say("<?xml version='1.0'?><stream:stream id='1' from='br1.pvp.net' xmlns:stream='x'><stream:features><mechanisms><mechanism>X-Riot-RSO-PAS</mechanism></mechanisms></stream:features>")
                "<auth" in text -> say(if ("<rso_token>token-1</rso_token><pas_token>$PAS</pas_token>" in text) "<success xmlns='s'/>" else "<failure><not-authorized/></failure>")
                "roster" in text && "type=\"get\"" in text -> say("""<iq type='result' id='$id'><query xmlns='jabber:iq:riotgames:roster'>
                    <item jid='ana@br1.pvp.net' puuid='ana' subscription='both'><state>offline</state><last_online>2026-11-27 16:50:44.360</last_online><id name='Ana &amp; Lú' tagline='BR1'/><note>duo</note></item>
                    <item jid='bia@br1.pvp.net' puuid='bia' subscription='both'><id name='Bia' tagline='X'/></item><item jid='caio@br1.pvp.net' puuid='caio' subscription='pending_in'><id name='Caio' tagline='Y'/></item></query></iq>""")
                "archive" in text -> say("<iq type='result' id='$id'><query xmlns='jabber:iq:riotgames:archive'><message id='m1' from='ana@br1.pvp.net/RC' to='$ME@br1.pvp.net' type='chat' stamp='2026-11-27 16:50:44.360'><body>1 &lt; 2 ❤</body></message></query></iq>")
                "Nobody" in text -> say("<iq type='error' id='$id'><error><item-not-found/></error></iq>")
                id != null -> say("<iq type='result' id='$id'/>")
            }
        }
    }
}

class ValorantTest {
    private val riot = FakeRiot()
    private class Browser(private val riot: FakeRiot) : Pages {
        val kept = CopyOnWriteArrayList<String>()
        @Volatile var signedIn = true
        @Volatile var wake: Long? = null
        @Volatile var page = "https://authenticate.riotgames.com/login?client_id=play-valorant-web-prod"
        override suspend fun hidden(use: suspend (Page) -> Unit) = use(object : Page {
            override suspend fun open(url: String) = Unit
            override suspend fun run(script: String) = page
        })
        override fun forget(sites: List<String>) { signedIn = false }
        override fun cookies(site: String) = if (signedIn) riot.cookies else null
        override fun keepCookies(site: String, headers: List<String>) { kept += headers }
        override fun wakeAt(time: Long?) { wake = time }
    }
    private val browser = Browser(riot)
    private val platform = object : FakePlatform(MemorySecrets()) { override val pages: Pages = browser }
    private val app = MinerApp(tempDir(), platform, "test", riotEndpoints = riot.endpoints, claimSecond = 5)
    private val v get() = app.look("valorant")

    private fun signIn() = runBlocking {
        app.start()
        assertFalse("still on Riot's page", app.signIn("valorant", "https://authenticate.riotgames.com/login#access_token=stolen", ""))
        riot.tokens = 1
        assertTrue(app.signIn("valorant", "https://playvalorant.com/opt_in#access_token=token-1&id_token=id&token_type=Bearer&expires_in=3600", ""))
        waitFor("everything") { v.obj("shop") != null && v.arr("matches").size == 3 && v.obj("pass") != null && v.arr("owned").size == 2 && v.int("level") == 214 && v.arr("busy").isEmpty() }
    }

    @Test fun `shows the account, shop, rank, matches, pass and skins`() {
        signIn()
        assertEquals("Coelho", v.str("name")); assertEquals("br", v.str("region"))
        val shop = v.obj("shop")
        assertEquals(listOf("Skin a" to 2475, "Skin b" to 875), shop.arr("daily").map { it.str("name") to it.int("cost") })
        assertEquals(listOf(false, true), shop.arr("daily").map { it.bool("owned") })
        assertEquals("buddy", shop.arr("accessories").single().str("kind"))
        assertEquals(7100, shop.arr("bundles").single().int("cost"))
        assertEquals("a knife costs twice a gun", 875 + 2 * 2475, v.int("value"))
        assertEquals("PLATINA 2", v.obj("rank").obj("now").str("name"))
        assertEquals("ranks before Ascendant are three higher today", "IMORTAL 1", v.obj("rank").obj("peak").str("name"))
        assertEquals("[1654,1642,1663]", v.obj("rank").arr("points").toString())
        assertEquals("ranked games missing from the history count too", listOf("m1" to 21, "m0" to -12, "lost" to 9), v.arr("matches").map { it.str("id") to it.int("rr") })
        assertEquals("without its details, a game still shows map and RR", listOf(false, false, true) to "Ascent", v.arr("matches").map { it.bool("partial") } to v.arr("matches").last().str("map"))
        val match = v.arr("matches").first()
        assertEquals(listOf("Ascent", "Jett", "3", "1", "20", "25", "21"), listOf("map", "agent", "us", "them", "kills", "headshots", "rr").map { match.str(it) })
        assertEquals("Cause dano", v.obj("pass").arr("missions").single().str("title"))
        assertEquals("Buddy", v.obj("pass").arr("next").first().str("name"))
        val skins = runBlocking { app.call("valorant.skins", obj()) } as JsonArray
        assertEquals("no standard looks, no random favorites", setOf("a", "b", "k"), skins.map { it.str("id") }.toSet())
        val board = runBlocking { app.call("valorant.match", obj("id" to "m1")) }
        assertEquals("a hidden name stays hidden", listOf("Coelho", ""), board.arr("teams")[0].arr("players").map { it.str("name") })
        assertTrue("your team first", board.arr("teams")[0].bool("mine") == true)
        assertFalse("needs no permanent service", app.isActive())
        runBlocking { app.call("valorant.logout", obj()) }
        assertFalse(v.bool("loggedIn")!!); assertFalse(browser.signedIn); assertNull(v.obj("shop"))
    }

    @Test fun `tells about the shop once, and about wished skins instead when there is one`() {
        signIn()
        waitFor("told") { platform.events.any { it.kind == "shop" } }
        assertEquals("Skin a, Skin b", platform.events.single { it.kind == "shop" }.title)
        waitFor("next look") { (browser.wake ?: 0) in now + 7_200_000..now + 8_400_000 }
        runBlocking { app.call("valorant.wish", obj("id" to "b", "on" to true)) }
        val visits = { riot.requests.count { it.startsWith("POST /na/store/v3") } }
        val before = visits()
        riot.seconds -= 3; app.valorant.refresh(force = true) // the same shop, read a moment later
        waitFor("read again") { visits() > before && v.arr("busy").isEmpty() }
        assertEquals("the same shop is announced once", 1, platform.events.size)
        riot.seconds = 90_000; riot.night = true // the next day
        app.valorant.refresh(force = true)
        waitFor("wish and night market") { platform.events.size == 3 }
        assertEquals(listOf("wish" to "Skin b", "night" to "Skin k"), platform.events.drop(1).map { it.kind to it.title })
        app.updateSettings { it.copy(valorant = ValorantSettings(false, false, false)) }
        waitFor("no more visits") { browser.wake == null }
    }

    @Test fun `one wish list for every account and every kind of item`() {
        runBlocking { app.call("valorant.wish", obj("id" to "bud-l1", "on" to true)) }
        signIn()
        val second = runBlocking { app.call("account.add", obj("service" to "valorant")) }.toString().trim('"')
        assertEquals("a new account wants the same", v.arr("wishlist"), app.look("valorant@$second").arr("wishlist"))
        waitFor("told") { platform.events.any { it.kind == "wish" } }
        assertEquals(listOf("Buddy", "3500 KC"), platform.events.first { it.kind == "wish" }.let { listOf(it.title, it.detail) })
        assertTrue(v.obj("shop").arr("accessories").single().bool("wished")!!)
        assertEquals("theirs already: worn copies count", listOf("bud-l1" to true), (runBlocking { app.call("valorant.things", obj("kind" to "buddy")) } as JsonArray).map { it.str("id") to it.bool("owned") })
        runBlocking { app.call("valorant.wish", obj("id" to "a", "on" to true)); app.call("valorant.buy", obj("item" to "a", "cost" to 2475, "currency" to ValorantEngine.VP)) }
        assertEquals("bought: nothing left to wish", listOf("bud-l1"), v.arr("wishlist").map { it.toString().trim('"') })
    }

    @Test fun `lists from before 2_5 join in the shared one`() {
        val dir = tempDir()
        java.io.File(dir, "valorant.json").writeText("""{"wishlist":["a","b"]}""")
        java.io.File(dir, "accounts/valorant-2").mkdirs(); java.io.File(dir, "accounts/valorant-2/valorant.json").writeText("""{"wishlist":["k"]}""")
        java.io.File(dir, "settings-v2.json").writeText("""{"accounts":[{"service":"valorant","id":"2","nick":""}]}""")
        val old = MinerApp(dir, object : FakePlatform(MemorySecrets()) {}, "test", riotEndpoints = riot.endpoints)
        assertEquals(setOf("a", "b", "k"), old.snapshot("valorant").arr("wishlist").map { it.toString().trim('"') }.toSet())
    }

    @Test fun `tells the pace the pass needs`() {
        val day = 86_400_000L
        val pass = Pass("p", "P", now - 10 * day, now + 20 * day, (0..4).map { PassLevel(if (it == 0) 0 else 10_000, "", "") } + PassLevel(50_000, "", ""), main = 5)
        val slow = ValorantEngine.pace(pass, PassState("p", 2, 2_000, emptyList()), now)
        assertEquals(listOf(5, 28_000, 1_400, 1_200, 4, 20), listOf("goal", "left", "perDay", "average", "reach", "days").map { slow.int(it) })
        assertEquals("the epilogue only after the pass itself", 6 to 50_000, ValorantEngine.pace(pass, PassState("p", 5, 0, emptyList()), now).let { it.int("goal") to it.int("left") })
        assertEquals("the last day still has a pace", 0, ValorantEngine.pace(pass, PassState("p", 6, 0, emptyList()), now + 30 * day).int("left"))
    }

    @Test fun `tells about a penalty, how long it lasts and when it is over`() {
        signIn()
        assertEquals(0, v.arr("penalties").size)
        val before = platform.events.size
        riot.penalties = listOf(riot.penalty("w", "WarningEffect", null), riot.penalty("q", "QueueRestrictionEffect", 30))
        app.valorant.refresh(force = true)
        waitFor("penalties") { v.arr("penalties").size == 2 && platform.events.size == before + 2 }
        assertEquals("what stops the account comes first", listOf("queue" to true, "warning" to false), v.arr("penalties").map { it.str("kind") to it.bool("blocks") })
        assertEquals("Queue dodge", v.arr("penalties").first().str("why"))
        assertEquals((now + 30 * 3_600_000L) / 1000, v.arr("penalties").first().long("ends")!! / 1000)
        assertTrue("next look right after the end", browser.wake!! <= now + 30 * 3_600_000L + 61_000)
        assertTrue("only the names of the fields go to the log", app.log.snapshot().any { "QueueRestrictionEffect(Reason)" in it.text } && app.log.snapshot().none { "secret" in it.text })
        app.valorant.refresh(force = true)
        waitFor("read again") { v.arr("busy").isEmpty() }
        assertEquals("told once", before + 2, platform.events.size)
        riot.penalties = emptyList()
        app.valorant.refresh(force = true)
        waitFor("over") { platform.events.any { it.kind == "penalty_over" } }
        assertEquals("a warning that expires is not news", 1, platform.events.count { it.kind == "penalty_over" })
        assertEquals(setOf("q", "w"), v.arr("served").map { it.str("id") }.toSet())
        // what Riot still lists after it is over goes to the history, without a notice
        val told = platform.events.size
        riot.penalties = listOf(riot.penalty("x", "XPMultiplierEffect", -5), riot.penalty("w", "RankedRatingPenaltyEffect", -9))
        app.valorant.refresh(force = true)
        waitFor("history") { v.arr("served").size == 3 }
        assertEquals("and Riot's word replaces an old label", mapOf("x" to "xp", "w" to "rr"), v.arr("served").associate { it.str("id") to it.str("kind") }.filterKeys { it != "q" })
        assertEquals(told, platform.events.size); assertTrue(v.arr("penalties").isEmpty())
        riot.penalties = listOf(riot.penalty("b", "GameBanEffect", 24 * 365 * 100))
        app.valorant.refresh(force = true)
        waitFor("banned") { v.arr("penalties").singleOrNull()?.bool("permanent") == true }
        assertTrue("still there, not a sign-in problem", v.bool("loggedIn")!! && v.str("problem") == null)
    }

    @Test fun `a penalty says which modes it is about`() {
        fun one(effect: String, inside: JsonObject) = Penalties.parse(obj("Penalties" to listOf(obj("ID" to "x", "Expiry" to at(5), effect to inside))), now).single()
        assertEquals("ban" to true, one("GameBanEffect", obj("Reason" to "x")).let { it.kind to it.blocks })
        assertEquals("a suspension of one mode isn't of the account", Triple("queue", listOf("competitive"), true), one("GameBanEffect", obj("Queues" to listOf("competitive"))).let { Triple(it.kind, it.queues, it.blocks) })
        for (way in listOf(one("PremierRestrictionEffect", obj()), one("QueueRestrictionEffect", obj("QueueIDs" to listOf("premier"))))) assertEquals("Premier only: plays everything else", "premier" to false, way.kind to way.blocks)
        assertEquals("not known to stop anybody", "riot" to false, one("RiotRestrictionEffect", obj("Type" to "x")).let { it.kind to it.blocks })
    }

    @Test fun `the self-test tells what the sign-in may do, without what it says`() {
        signIn()
        val lines = (runBlocking { app.call("diagnose", obj()) }).str("report")!!.lines().filter { "Valorant reach" in it }
        assertEquals(6, lines.size)
        assertTrue(lines.last(), lines.last().endsWith("Valorant reach: ban: 1 restrictions [TIME_BAN]"))
        assertTrue(lines.first(), lines.first().endsWith("Valorant reach: settings: HTTP 403, 6 characters; with more permissions: HTTP 200, 20 characters"))
        assertFalse(lines.any { "secret" in it })
    }

    private fun buy(id: String, cost: Int, currency: String = ValorantEngine.VP) = runCatching { runBlocking { app.call("valorant.buy", obj("item" to id, "cost" to cost, "currency" to currency)) } }

    @Test fun `buys what the user saw, once, and tells what it cost`() {
        riot.night = true
        riot.tokens = 1
        runBlocking { app.start(); app.signIn("valorant", "https://playvalorant.com/opt_in#access_token=token-1&id_token=id&expires_in=3600", "") }
        val done = buy("a", 2475).getOrThrow()
        assertEquals(2475 to 525, done.int("paid") to done.int("left"))
        assertTrue("shown as owned at once", v.obj("shop").arr("daily").first { it.str("id") == "a" }.bool("owned") == true)
        assertEquals("Skin a", app.look("history").arr("events").first { it.str("kind") == "bought" }.str("title"))
        assertEquals("accessories cost Kingdom Credits", 3500, buy("bud-l1", 3500, ValorantEngine.KC).getOrThrow().int("paid"))
        riot.wallet[ValorantEngine.VP] = 4000
        assertEquals("the night market's own order number, or it would cost the full price", 3465, buy("k", 3465).getOrThrow().int("paid"))
        assertEquals(listOf("a-l1", "bud-l1", "night-k"), riot.orders)
    }

    @Test fun `never orders something else than what the user saw`() {
        signIn()
        for ((why, attempt) in listOf(
            "buy_price" to { buy("a", 1775) }, "buy_price" to { buy("a", 2475, ValorantEngine.KC) }, "buy_gone" to { buy("nothing", 2475) },
            "buy_owned" to { buy("b", 875) }, "buy_gone" to { buy("k", 3300) }, // bundles: their order number may charge the full price
        )) assertEquals(why, attempt().exceptionOrNull()?.message)
        riot.wallet[ValorantEngine.VP] = 2474
        assertEquals("buy_balance", buy("a", 2475).exceptionOrNull()?.message)
        assertEquals(emptyList<String>(), riot.orders)
    }

    @Test fun `an order without an answer is never repeated, the balance tells what happened`() {
        signIn()
        riot.orderGoes = "down"
        assertEquals("buy_unknown", buy("a", 2475).exceptionOrNull()?.message)
        riot.orderGoes = "refused"
        assertEquals("buy_refused", buy("a", 2475).exceptionOrNull()?.message)
        riot.orderGoes = "lost"
        assertEquals(2475, buy("a", 2475).getOrThrow().int("paid"))
        assertEquals("one order per tap", 3, riot.orders.size)
    }

    @Test fun `shows the region's best and players who show their name, nobody else`() {
        signIn()
        val board = ask("leaderboard", "from" to 0)
        assertEquals(listOf("Best#1" to "top-1", "" to ""), board.arr("players").map { it.str("name") to it.str("id") })
        assertFalse("not even in the data", "Secret" in board.toString() || "secret-2" in board.toString())
        val players = ask("match", "id" to "m1").arr("teams").flatMap { it.arr("players") }
        assertEquals("me, a hidden friend, and one who can be looked at", listOf("", "", "rival"), players.map { it.str("id") })
        val rival = ask("profile", "id" to "rival")
        assertEquals(listOf("Rival", "IMORTAL 1", "12"), listOf(rival.str("name"), rival.obj("rank").obj("now").str("name"), rival.obj("rank").str("rr")))
        assertEquals(listOf("Ascent" to 18), rival.arr("matches").map { it.str("map") to it.int("rr") })
        assertEquals("hidden_player", runCatching { ask("profile", "id" to "friend") }.exceptionOrNull()?.message)
        assertTrue(runCatching { ask("profile", "id" to "../x") }.isFailure)
    }

    @Test fun `reads the game's mail, without other people's names, and deletes on request`() {
        signIn()
        waitFor("mail") { v.arr("mail").size == 1 }
        assertEquals(listOf("Comms abuse text", "reporter_feedback", "true"), v.arr("mail").single().let { listOf(it.str("title"), it.str("kind"), it.str("new")) })
        assertFalse("Somebody" in v.toString())
        ask("deleteMail", "id" to "mail-1")
        assertEquals(listOf("mail-1") to 0, riot.deleted.toList() to v.arr("mail").size)
        assertTrue(runCatching { ask("deleteMail", "id" to "../x") }.isFailure); assertEquals(1, riot.deleted.size)
    }

    @Test fun `a draw is neither won nor lost`() {
        fun played(us: Int, them: Int, won: Boolean, at: Long) = Played("m$at", "competitive", "", "", won, us, them, true, 10, 10, 1, 200, 20, at, format = Played.NOW, rounds = us + them)
        val all = Career.summary(listOf(played(14, 14, false, 3), played(13, 5, true, 2), played(13, 9, true, 1)), "", CatalogData(), 10)
        assertEquals(listOf(3, 2, 2, 2), listOf("games", "decided", "won", "streak").map { all.int(it) })
        assertEquals(listOf(true, false, false), all.arr("matches").map { it.bool("draw") })
    }

    @Test fun `follows the party, agent select and the match`() {
        signIn(); waitFor("rank") { v.obj("rank") != null }
        val live = { v.obj("live") }
        Thread.sleep(150)
        assertEquals("nobody is looking: nothing is asked", "", live().str("phase")); assertEquals(0, riot.glzPaths.size)
        ask("live", "on" to true)
        waitFor("closed") { live().str("phase") == "off" }
        riot.loop = "MENUS"
        waitFor("party") { live().obj("party")?.arr("members").orEmpty().size == 2 && live().obj("party").arr("members").all { it.str("name") != "" } }
        assertEquals(listOf("competitive", "true", "ABC123"), live().obj("party").let { listOf(it.str("queue"), it.str("owner"), it.str("code")) })
        ask("party", "what" to "search", "value" to "true")
        waitFor("queue") { live().str("phase") == "queue" }
        assertEquals(1_700_000_000_000, live().obj("party").long("since"))
        for ((what, value) in listOf("queue" to "unrated", "ready" to "false", "open" to "true", "code" to "false", "invite" to "Ana Lu#BR 1", "join" to "abc123")) ask("party", "what" to what, "value" to value)
        assertEquals(listOf("POST /matchmaking/join {}", """POST /queue {"queueId":"unrated"}""", """POST /members/$ME/setReady {"ready":false}""", """POST /accessibility {"accessibility":"OPEN"}""", "DELETE /invitecode ", "POST /invites/name/Ana%20Lu/tag/BR%201 {}", "POST joinbycode/ABC123 {}"), riot.party.toList())
        assertEquals("live_name", runCatching { ask("party", "what" to "invite", "value" to "nobody") }.exceptionOrNull()?.message)
        assertEquals("live_code", runCatching { ask("party", "what" to "join", "value" to "../x") }.exceptionOrNull()?.message)

        ask("savePreset", "name" to "Ascent look"); val preset = v.obj("loadout").arr("presets").single().str("id")!!
        ask("mapPreset", "map" to "/Game/Maps/Ascent/Ascent", "preset" to preset)
        riot.loop = "PREGAME"
        waitFor("select") { live().str("phase") == "select" && live().obj("lobby").arr("players").let { it.size == 3 && it[0].str("rank") == "PLATINA 2" && it[1].str("name") == "Friend" } }
        val lobby = live().obj("lobby")
        assertEquals(listOf("Ascent", "competitive", "São Paulo", "true"), listOf("map", "queue", "server", "attacks").map { lobby.str(it) })
        val players = lobby.arr("players")
        assertEquals("who hides the name has none, unless they are in the party", listOf("Coelho", "Friend", ""), players.map { it.str("name") })
        assertEquals(listOf("", "", ""), players.map { it.str("id") }.let { listOf(it[0], it[2], "") }); assertFalse("stranger" in live().toString())
        assertEquals("Jett", players[0].str("agent")); assertEquals(0, players[2].int("level"))
        waitFor("told") { platform.events.any { it.kind == "match_found" && it.title == "Ascent" } }

        riot.loop = "INGAME"
        waitFor("match") { live().str("phase") == "match" && live().obj("lobby").arr("players").size == 4 }
        waitFor("skins") { live().obj("lobby").arr("players").any { it.arr("skins").isNotEmpty() } }
        assertEquals(listOf(true, true, true, false), live().obj("lobby").arr("players").map { it.bool("ally") })
        riot.loop = "MENUS"
        waitFor("over") { live().str("phase") in setOf("menu", "queue") }
        ask("live", "on" to false); val asked = run { Thread.sleep(100); riot.glzPaths.size }
        Thread.sleep(200)
        assertEquals("the screen closed: no more questions", asked, riot.glzPaths.size); assertEquals("", live().str("phase"))
        assertTrue("never picks agents or leaves matches", riot.glzPaths.none { p -> listOf("/select/", "/lock/", "/quit", "/disassociate").any { it in p } })
    }

    @Test fun `talks to friends while their screen is open`() {
        signIn(); val friends = { v.obj("friends") }
        val ana = { friends().arr("list").first { it.str("id") == "ana" } }
        assertEquals("nobody is looking: no connection", 0, riot.chat.visits); assertEquals("", friends().str("phase"))
        ask("friends", "on" to true)
        runCatching { waitFor("friends") { friends().str("phase") == "on" } }.onFailure { throw AssertionError("${app.look("log").toString().takeLast(700)} ${riot.chat.heard.toString().takeLast(900)}") }
        assertEquals("the server Riot named", "br.chat.si.riotgames.com:5223", riot.chatServer)
        assertEquals(listOf("Ana & Lú", "BR1", "duo", "off"), listOf("name", "tag", "note", "state").map { ana().str(it) }); assertEquals(Instant.parse("2026-11-27T16:50:44.360Z").toEpochMilli(), ana().long("last"))
        assertEquals(listOf("Caio" to true), friends().arr("asks").map { it.str("name") to it.bool("incoming") })

        val p = obj("isValid" to true, "matchPresenceData" to obj("sessionLoopState" to "INGAME", "matchMap" to "/Game/Maps/Ascent/Ascent", "queueId" to "competitive"), "partyPresenceData" to obj("partySize" to 2, "maxPartySize" to 5, "partyOwnerMatchScoreAllyTeam" to 7, "partyOwnerMatchScoreEnemyTeam" to 4), "playerPresenceData" to obj("competitiveTier" to 24)).toString()
        fun arrives(who: String, data: String) = "<presence from='$who@br1.pvp.net/RC-1'><games><keystone><st>chat</st></keystone><valorant><st>chat</st><p>${data.encodeUtf8().base64()}</p></valorant></games><show>chat</show></presence>"
        ask("bell", "id" to "ana", "on" to true)
        riot.chat.say(arrives("ana", p) + "<presence from='bia@br1.pvp.net/M'><show>mobile</show></presence>")
        waitFor("in a match") { ana().str("state") == "match" }
        assertEquals(listOf("Ascent", "competitive", "7", "4", "2"), listOf("map", "queue", "ours", "theirs", "party").map { ana().str(it) }); assertEquals("ana", friends().arr("list").first().str("id"))

        ask("friend", "what" to "talk", "id" to "ana")
        assertEquals(listOf("1 < 2 ❤"), friends().obj("talk").arr("lines").map { it.str("text") })
        ask("friend", "what" to "send", "id" to "ana", "text" to "a <b> & \"c\"\u0007")
        waitFor("sent") { riot.chat.heard.any { "<body>a &lt;b&gt; &amp; &quot;c&quot;</body>" in it } }
        riot.chat.say("<message id='m2' from='ana@br1.pvp.net/RC' to='x' type='chat'><body>oi</body></message><message id='m3' from='bia@br1.pvp.net/RC' type='chat'><body>hey</body></message>")
        waitFor("answers") { friends().obj("talk").arr("lines").size == 3 && friends().int("unread") == 1 }
        assertTrue("on screen: no notice", platform.events.none { it.kind == "friend_message" })

        ask("friend", "what" to "add", "text" to "Dani#7")
        assertTrue(riot.chat.heard.any { """<item subscription="pending_out"><id name="Dani" tagline="7"/></item>""" in it })
        assertEquals("friends_refused", runCatching { ask("friend", "what" to "add", "text" to "Nobody#0") }.exceptionOrNull()?.message)
        ask("friend", "what" to "accept", "id" to "caio")
        riot.chat.say("<iq type='set'><query xmlns='jabber:iq:riotgames:roster'><item jid='caio@br1.pvp.net' subscription='both'><id name='Caio' tagline='Y'/></item></query></iq>")
        waitFor("new friend") { friends().arr("asks").isEmpty() && friends().arr("list").size == 3 }

        // the bell keeps it connected with the app closed, and it comes back by itself
        app.visibilityChanged(false); riot.chat.say("<presence from='ana@br1.pvp.net/RC-1' type='unavailable'/>")
        waitFor("gone") { ana().str("state") == "off" }
        Thread.sleep(100); riot.chat.say(arrives("ana", p)); waitFor("told") { platform.events.any { it.kind == "friend_on" && it.title == "Ana & Lú" } }
        riot.chat.say("<presence from='bia@br1.pvp.net/M' type='available'><platform>absent</platform><show>mobile</show><last_online>2026-12-01 06:50:07.245</last_online></presence>")
        waitFor("absent") { friends().arr("list").first { it.str("id") == "bia" }.let { it.str("state") == "off" && it.long("last") == Instant.parse("2026-12-01T06:50:07.245Z").toEpochMilli() } }
        riot.chat.drop(); waitFor("again") { riot.chat.visits == 2 && friends().str("phase") == "on" }
        app.visibilityChanged(true); ask("friends", "on" to false); assertEquals("on", friends().str("phase"))
        runBlocking { app.call("settings.set", obj("valorant" to obj("friends" to false))) }
        waitFor("hangs up") { friends().str("phase") == "" }
        assertTrue("hanging up is no problem", app.look("log").toString().let { "Socket closed" !in it && "connection abort" !in it })

        // the self-test connects without friends seeing it
        val seen = riot.chat.heard.count { "<presence" in it }
        assertEquals("connected to br1.pvp.net, 2 friends; state, last_online, id, note", runBlocking { withContext(app.scope.coroutineContext) { app.valorant.friends.test() } })
        assertEquals(seen, riot.chat.heard.count { "<presence" in it }); waitFor("hangs up again") { friends().str("phase") == "" }
    }

    @Test fun `an event's pass comes beside the act's`() {
        signIn()
        val pass = v.obj("pass"); assertEquals("Passe VI", pass.str("name"))
        assertEquals(listOf("Passe Arcano", "1", "2", "900", "4500", "Card 2"), pass.arr("events").single().let { listOf(it.str("name"), it.str("level"), it.str("levels"), it.str("xp"), it.str("need"), it.arr("next").single().str("name")) })
    }

    @Test fun `the pickers show what the account lacks only when asked`() {
        signIn()
        fun names(place: String, all: Boolean) = ask("gear", "place" to place, "all" to all).let { it as JsonArray }.map { "${it.str("name")} ${it.bool("own")}" }
        assertTrue(names("card", false).all { it.endsWith("true") }); assertTrue(names("card", true).size > names("card", false).size); assertTrue(names("card", true).last().endsWith("false"))
        assertTrue(names("vandal-gun", true).any { it.endsWith("false") }); assertTrue(names("vandal-gun", false).none { it.endsWith("false") })
        assertEquals("https://x/s2.gif", (ask("gear", "place" to "expression", "all" to true) as JsonArray).first { it.str("name") == "Spray 2" }.str("moving"))
    }

    @Test fun `puts a crosshair with two colors in the game and touches nothing else`() {
        signIn()
        fun error(method: String, vararg args: Pair<String, Any?>) = runCatching { ask(method, *args) }.exceptionOrNull()?.message
        assertEquals("only with the owner's permission", "aim_consent", error("aims")); assertEquals(0, riot.asGame)
        runBlocking { app.call("settings.set", obj("valorant" to obj("aim" to true))) }
        val mine = ask("aims")
        assertEquals(listOf("Main", "Ranked"), mine.arr("list").map { it.str("name") }); assertEquals(listOf("1", "true", "false"), listOf("current", "room", "undo").map { mine.str(it) })
        val read = mine.arr("list")[0]
        assertEquals(listOf("5", "6", "3", "1", "7", "000000"), listOf(read.obj("P").str("c"), read.obj("P").str("0l"), read.obj("P").str("0o"), read.obj("").str("p"), read.obj("S").str("c"), read.obj("k").str("P")))

        val before = riot.game
        val spec = obj("" to obj("s" to 0, "p" to 1), "P" to obj("c" to 8, "u" to "FF00B4FF", "h" to 1, "t" to 2, "o" to 1, "0b" to 1, "0l" to 5, "0a" to 7, "1b" to 0), "A" to obj("c" to 1), "S" to obj("d" to 0, "c" to 7), "k" to obj("P" to "00FF00", "A" to "000000"))
        val after = ask("sendAim", "aim" to spec, "name" to "Two colors", "at" to -1)
        assertEquals(listOf("2", "true"), listOf("current", "undo").map { after.str(it) })
        val aims = GameSettings.aims(riot.game)!!
        assertEquals(listOf("Main", "Ranked", "Two colors"), aims.arr("profiles").map { it.str("profileName") }); assertEquals("the others stay as they were", GameSettings.aims(before)!!.arr("profiles"), aims.arr("profiles").take(2))
        val sent = aims.arr("profiles")[2]
        assertEquals(listOf(255, 0, 180) to listOf(0, 255, 0), listOf("r", "g", "b").map { sent.obj("primary").obj("colorCustom").int(it) } to listOf("r", "g", "b").map { sent.obj("primary").obj("outlineColor").int(it) })
        assertEquals(listOf(true, true, true), listOf(sent.obj("primary").bool("bUseCustomColor"), sent.bool("bUseAdvancedOptions"), sent.obj("primary").bool("bShowSpectatedPlayerCrosshair")))
        assertEquals("opacity can't be more than all of it", 1.0, sent.obj("primary").obj("innerLines").prim("opacity")!!.content.toDouble(), 0.0); assertEquals(false, sent.obj("primary").obj("outerLines").bool("bShowLines")); assertEquals(false, sent.obj("sniper").bool("bDisplayCenterDot"))
        fun rest(settings: JsonObject) = settings.mapValues { (_, v) -> if (v is JsonArray) v.filter { "rosshair" !in it.str("settingEnum").orEmpty() } else v }
        assertEquals("keys, sensitivity and the rest: to the letter", rest(before).toString(), rest(riot.game).toString())
        fun loose(name: String) = listOf("stringSettings", "boolSettings", "floatSettings").flatMap { riot.game.arr(it) }.filter { it.str("settingEnum")!!.endsWith("::$name") }.map { it.str("value") }
        assertEquals("what the game shows is apart from the list: all of it is the new one's, without what has its usual value", listOf(listOf("Two colors"), listOf("(R=255,G=0,B=180,A=255)"), listOf("(R=0,G=255,B=0,A=255)"), listOf("true"), listOf("5"), listOf("false"), emptyList(), emptyList()),
            listOf("CrosshairProfileName", "CrosshairColorCustom", "CrosshairOutlineColor", "CrosshairUseCustomColor", "CrosshairInnerLinesLineLength", "CrosshairOuterLinesShowLines", "CrosshairHasOutline", "CrosshairADSHasOutline").map(::loose).map { l -> l.map { it?.removeSuffix(".0") } })
        assertEquals("a color the game doesn't have would become white: the plain one stays one of its eight", 0, sent.obj("primary").obj("color").int("r"))

        // in the place of another, which must still be there
        assertEquals("aim_moved", error("sendAim", "aim" to spec, "name" to "x", "at" to 0, "was" to "Other"))
        ask("sendAim", "aim" to spec, "name" to "", "at" to 0, "was" to "Main")
        assertEquals(listOf("Main", "Ranked", "Two colors"), GameSettings.aims(riot.game)!!.arr("profiles").map { it.str("profileName") })
        assertEquals("true", ask("undoAim").str("undo")); assertEquals(aims, GameSettings.aims(riot.game)); assertEquals("nothing left to undo", "false", ask("undoAim").str("undo")); assertEquals("the very first ones, whole", whole(before), whole(riot.game)); assertEquals("aim_none", error("undoAim"))

        // an old session is not an open game; with it open the crosshair goes too, and the app says so
        riot.game = riot.settingsWith(riot.aims("Main", "Ranked"))
        riot.staleSession = true; assertEquals("false", ask("sendAim", "aim" to spec, "name" to "One", "at" to -1).str("open")); riot.staleSession = false
        val beforeTwo = riot.game
        riot.loop = "MENUS"; val open = ask("sendAim", "aim" to spec, "name" to "Two", "at" to -1); riot.loop = ""
        assertEquals(listOf("true", "false", "3"), listOf(open.str("open"), open.str("lost"), open.str("current")))
        runBlocking { app.call("valorant.stopAim", obj()) } // or it would be put back before we look
        riot.game = beforeTwo; assertEquals("the game wrote its own over ours", listOf("true", "false"), ask("aims").let { listOf(it.str("lost"), it.str("undo")) })

        // somebody changed a crosshair in the game after us: undoing would lose it
        riot.game = riot.settingsWith(riot.aims("Main")); ask("sendAim", "aim" to spec, "name" to "x", "at" to -1); assertEquals("true", ask("aims").str("undo"))
        riot.game = riot.settingsWith(riot.aims("Main", "Changed in the game")); assertEquals("false", ask("aims").str("undo")); assertEquals("aim_moved", error("undoAim"))
        assertEquals(listOf("Main", "Changed in the game"), GameSettings.aims(riot.game)!!.arr("profiles").map { it.str("profileName") })

        val saves = riot.saves
        riot.game = riot.settingsWith(riot.aims(*Array(15) { "Aim $it" })); assertEquals("aim_full", error("sendAim", "aim" to spec, "name" to "x", "at" to -1)); assertEquals(saves, riot.saves)
        riot.keepsAims = false; assertEquals("Riot said yes but kept the old one", "aim_refused", error("sendAim", "aim" to spec, "name" to "x", "at" to 0, "was" to "Aim 0"))
        assertFalse("nothing of the settings in what the screens get or in the log", listOf("MouseSensitivity", "SpaceBar", "Bearer").any { it in v.toString() || it in app.look("log").toString() })
        assertEquals("one pass for all of it", 1, riot.asGame)
    }

    @Test fun `with the game open a crosshair is kept until the game closes`() {
        signIn(); runBlocking { app.call("settings.set", obj("valorant" to obj("aim" to true))) }
        val spec = obj("" to obj("p" to 1), "P" to obj("c" to 5, "h" to 1), "A" to obj(), "S" to obj(), "k" to obj("P" to "FF0000"))
        fun names() = GameSettings.aims(riot.game)!!.arr("profiles").map { it.str("profileName") }
        fun send(name: String, at: Int = -1, was: String = "") = ask("sendAim", "aim" to spec, "name" to name, "at" to at, "was" to was)
        /** Closing its Settings screen, the game writes what it has had in memory since it started, and whatever was changed there. */
        fun gameSaves(settings: JsonObject) { riot.game = settings; riot.modified += 30 }

        riot.loop = "MENUS"; val memory = riot.game
        assertEquals("true", send("Red").str("open")); waitFor("kept") { v.obj("aimWait").str("name") == "Red" }; waitFor("awake") { platform.activity.lastOrNull() == true }
        val faster = JsonObject(memory + ("floatSettings" to toJson(listOf(obj("settingEnum" to "EAresFloatSettingName::MouseSensitivity", "value" to 0.5)))))
        gameSaves(faster); waitFor("put back") { names() == listOf("Main", "Ranked", "Red") }
        assertEquals("what the user changed in the game stays", "0.5", riot.game.arr("floatSettings").first { "Mouse" in it.str("settingEnum")!! }.str("value"))
        gameSaves(faster); waitFor("again") { names().size == 3 && v.obj("aimWait").int("again") == 2 }
        assertTrue("nothing to say yet", platform.events.none { it.kind == "aim_ready" })
        riot.loop = ""; waitFor("ready") { platform.events.any { it.kind == "aim_ready" && it.title == "Red" } }
        waitFor("rest") { v.obj("aimWait") == null && platform.activity.last() == false }; assertEquals(listOf("Main", "Ranked", "Red"), names())
        assertEquals("one step back is before it all", 2, ask("undoAim").arr("list").size)

        // in the place of another; the game closes in the very moment it wrote its own
        riot.loop = "MENUS"; send("Blue", 0, "Main"); waitFor("kept") { v.obj("aimWait") != null }
        gameSaves(memory); riot.loop = ""; waitFor("ready") { platform.events.count { it.kind == "aim_ready" } == 2 }; assertEquals(listOf("Blue", "Ranked"), names())

        // another one sent while the first is being watched: only the new one is kept from then on
        riot.game = memory; riot.loop = "MENUS"; send("First"); waitFor("kept") { v.obj("aimWait") != null }
        repeat(8) { gameSaves(memory); Thread.sleep(20L + it * 7); send("Second $it") }
        gameSaves(memory); waitFor("the last one") { names() == listOf("Main", "Ranked", "Second 7") }; Thread.sleep(300); assertEquals(listOf("Main", "Ranked", "Second 7"), names())
        assertEquals("a refusal leaves the watch as it was", "aim_moved", runCatching { send("Third", 0, "Nobody") }.exceptionOrNull()?.message); gameSaves(memory); waitFor("still watched") { names().last() == "Second 7" }
        runBlocking { app.call("valorant.stopAim", obj()) }; gameSaves(riot.settingsWith(riot.aims("Blue", "Ranked")))

        // the game started again and has it: what it writes from now on is the user's business
        riot.loop = "MENUS"; send("Green"); waitFor("kept") { v.obj("aimWait") != null }
        gameSaves(JsonObject(riot.game + ("floatSettings" to JsonArray(riot.game.arr("floatSettings").map { if ("Mouse" in it.str("settingEnum")!!) JsonObject(it as JsonObject + ("value" to JsonPrimitive(0.7))) else it })))); waitFor("read") { v.obj("aimWait") == null }
        gameSaves(memory); Thread.sleep(300); assertEquals(listOf("Main", "Ranked"), names())

        // undoing, or stopping, leaves the game alone
        send("Pink"); waitFor("kept") { v.obj("aimWait") != null }; ask("undoAim"); Thread.sleep(300); assertEquals(listOf("Main", "Ranked"), names())
        send("Pink"); waitFor("kept") { v.obj("aimWait") != null }; runBlocking { app.call("valorant.stopAim", obj()) }; gameSaves(memory); Thread.sleep(300); assertEquals(listOf("Main", "Ranked"), names())
        riot.loop = ""
    }

    /** A document whatever the order of its settings. */
    private fun whole(settings: JsonObject) = settings.mapValues { (_, v) -> if (v is JsonArray) v.toSet() else v }

    @Test fun `the crosshair in use goes to the screen of the game, as in the files of 2026-12-26`() {
        signIn(); runBlocking { app.call("settings.set", obj("valorant" to obj("aim" to true))) }
        fun set(kind: String, name: String, value: Any) = obj("settingEnum" to "EAres${kind}SettingName::$name", "value" to value)
        // the account of the test: green, short lines, full outline; the game leaves out what has its usual value
        val green = riot.aim("Mine").let { a ->
            val main = a.obj("primary")!!
            JsonObject(a + ("bUseAdvancedOptions" to JsonPrimitive(true)) + ("primary" to JsonObject(main + ("color" to obj("r" to 127, "g" to 255, "b" to 0, "a" to 255)) + ("outlineOpacity" to JsonPrimitive(1)) + ("innerLines" to JsonObject(main.obj("innerLines")!! + ("lineLength" to JsonPrimitive(5)) + ("lineLengthVertical" to JsonPrimitive(5)) + ("lineOffset" to JsonPrimitive(0)) + ("opacity" to JsonPrimitive(1)))) + ("outerLines" to JsonObject(main.obj("outerLines")!! + ("bShowLines" to JsonPrimitive(false)))))))
        }
        val plain = riot.settingsWith(obj("currentProfile" to 1, "profiles" to listOf(riot.aim("Main"), green)))
        fun screen(vararg more: JsonObject) = JsonObject(plain + ("stringSettings" to JsonArray(plain.arr("stringSettings").filter { "CrosshairColor" !in it.str("settingEnum")!! } + set("String", "CrosshairProfileName", "Mine") + more)) +
            ("boolSettings" to JsonArray(plain.arr("boolSettings") + set("Bool", "CrosshairOuterLinesShowLines", false) + set("Bool", "CrosshairUseAdvancedOptions", true) + set("Bool", "ShowSpecatedPlayerCrosshair", false))) +
            ("floatSettings" to JsonArray(plain.arr("floatSettings") + set("Float", "CrosshairInnerLinesLineLength", 5) + set("Float", "CrosshairInnerLinesLineLengthVertical", 5) + set("Float", "CrosshairInnerLinesLineOffset", 0) + set("Float", "CrosshairInnerLinesOpacity", 1) + set("Float", "CrosshairOutlineOpacity", 1) + set("Float", "CrosshairSniperCenterDotOpacity", 0.75))))
        riot.game = screen(set("String", "CrosshairColor", "(R=127,G=255,B=0,A=255)"))
        val before = riot.game

        val spec = obj("" to obj("p" to 1), "P" to obj("c" to 0, "h" to 1, "0l" to 9), "A" to obj(), "S" to obj(), "k" to obj("P" to "FF0000"))
        ask("sendAim", "aim" to spec, "name" to "New", "at" to -1)
        fun loose() = listOf("stringSettings", "boolSettings", "floatSettings").flatMap { riot.game.arr(it) }.associate { it.str("settingEnum")!!.substringAfter("::") to it.str("value")!!.removeSuffix(".0") }
        assertEquals("nothing of the green one is left", listOf(null, "9", "(R=255,G=0,B=0,A=255)", "New"), listOf("CrosshairColor", "CrosshairInnerLinesLineLength", "CrosshairOutlineColor", "CrosshairProfileName").map { loose()[it] })
        assertEquals("what isn't of a crosshair of the list stays", "false", loose()["ShowSpecatedPlayerCrosshair"])
        ask("undoAim"); assertEquals("undone: the document as it was, the screen too", whole(before), whole(riot.game))

        // the other account of the test: the list stayed behind what the game shows (3 lines long there, 7 by 11 on the screen, with an outline)
        val behind = JsonObject(green + ("primary" to JsonObject(green.obj("primary")!! + ("bHasOutline" to JsonPrimitive(false)) + ("innerLines" to JsonObject(green.obj("primary").obj("innerLines")!! + ("lineLength" to JsonPrimitive(3)))))))
        riot.game = screen(set("String", "CrosshairColor", "(R=127,G=255,B=0,A=255)")).let { d -> JsonObject(d + ("stringSettings" to JsonArray(d.arr("stringSettings").map { if ("Saved" in it.str("settingEnum")!!) JsonObject(it as JsonObject + ("value" to JsonPrimitive(obj("currentProfile" to 1, "profiles" to listOf(riot.aim("Main"), behind)).toString()))) else it }))) }
        val drifted = riot.game
        ask("aims").arr("list")[1].obj("P").let { assertEquals("the app shows what the player sees", listOf("5", "1", "2"), listOf(it.str("0l"), it.str("h"), it.str("c"))) }
        assertEquals("false", ask("wearAim", "at" to 0, "was" to "Main").str("lost")); assertEquals(listOf("(R=0,G=255,B=255,A=255)", null), listOf("CrosshairColor", "CrosshairInnerLinesLineLength").map { loose()[it] })
        val kept = GameSettings.aims(riot.game)!!.arr("profiles")[1].obj("primary"); assertEquals("and keeps it that way when another one takes its place", listOf<Any?>(5, true), listOf(kept.obj("innerLines").int("lineLength"), kept.bool("bHasOutline")))
        ask("wearAim", "at" to 1, "was" to "Mine"); assertEquals(listOf("(R=127,G=255,B=0,A=255)", "5"), listOf("CrosshairColor", "CrosshairInnerLinesLineLength").map { loose()[it] })
        ask("undoAim"); ask("undoAim"); assertEquals(whole(drifted), whole(riot.game)); assertEquals("nothing was lost", "false", ask("aims").str("lost"))
        assertEquals("aim_moved", runCatching { ask("wearAim", "at" to 1, "was" to "Other") }.exceptionOrNull()?.message)
    }

    @Test fun `sending a crosshair when things go wrong`() {
        signIn(); runBlocking { app.call("settings.set", obj("valorant" to obj("aim" to true))) }
        fun error(method: String, vararg args: Pair<String, Any?>) = runCatching { ask(method, *args) }.exceptionOrNull()?.message
        val spec = obj("" to obj("p" to 1), "P" to obj("c" to 5, "h" to 1, "0a" to 0.8), "A" to obj(), "S" to obj(), "k" to obj("P" to "FF0000"))
        fun send(name: String, at: Int = -1, was: String = "") = ask("sendAim", "aim" to spec, "name" to name, "at" to at, "was" to was)
        fun names() = GameSettings.aims(riot.game)!!.arr("profiles").map { it.str("profileName") }

        // who saved last: the app, and then the game, which writes the same crosshairs in its own way
        assertEquals(listOf("app", "1798000001000"), send("Mine").let { listOf(it.str("last"), it.str("saved")) })
        riot.game = riot.settingsWith(json.parseToJsonElement(GameSettings.aims(riot.game).toString().replace("\"lineLength\":6,", "\"lineLength\":6.0,").replace(":0.8,", ":0.80000001192092896,")) as JsonObject); riot.modified += 60
        assertEquals("the same crosshairs are the same", listOf("game", "true", "false"), ask("aims").let { listOf(it.str("last"), it.str("undo"), it.str("lost")) })

        // Riot refuses: nothing to undo but what there was
        riot.keepsAims = false; riot.putFails = "500"; assertEquals("aim_refused", error("sendAim", "aim" to spec, "name" to "Refused", "at" to -1)); assertEquals("true", ask("aims").str("undo"))
        // the answer never arrives, but the crosshair did: it is sent once, and what Riot has tells it went well
        riot.keepsAims = true; riot.putFails = "cut"; val saves = riot.saves
        assertEquals("true", send("Cut").str("undo")); assertEquals(saves + 1, riot.saves); assertEquals(listOf("Main", "Ranked", "Mine", "Cut"), names())
        // neither did: the way back stays what it was
        riot.keepsAims = false; assertNotNull(error("sendAim", "aim" to spec, "name" to "Never", "at" to -1)); assertEquals("true", ask("aims").str("undo")); riot.putFails = ""; riot.keepsAims = true
        ask("undoAim"); assertEquals(listOf("Main", "Ranked", "Mine"), names())
        // a pass that died is asked for again, once
        riot.oldPass = true; assertEquals("3", ask("aims").arr("list").size.toString()); assertEquals(2, riot.asGame)

        // Riot may say when it was saved as text, or not at all: who saved is known without it
        riot.saysWhen = "text"; assertEquals(riot.modified * 1000, ask("aims").long("saved")); riot.saysWhen = "nothing"; assertEquals(listOf("0", "app"), send("Again", 2, "Mine").let { listOf(it.str("saved"), it.str("last")) }); ask("undoAim"); riot.saysWhen = ""
        assertTrue("it checks the rest too", app.look("log").toString().contains("keys, sensitivity and the rest are as they were"))

        // odd documents: no outline color or aim sections, a current one that isn't there, names with anything in them
        val bare = JsonObject(riot.aim("Bare \"❤\" \\ \n x").let { it - "aDS" - "focusMode" + ("primary" to JsonObject(it.obj("primary")!! - "outlineColor" - "colorCustom")) })
        riot.game = riot.settingsWith(obj("currentProfile" to 9, "profiles" to listOf(bare)))
        val odd = ask("aims"); assertEquals("Bare \"❤\" \\ \n x", odd.arr("list").single().str("name")); assertEquals("000000", odd.arr("list").single().obj("k").str("P"))
        send("Over", 0, "Bare \"❤\" \\ \n x"); GameSettings.aims(riot.game)!!.arr("profiles").single().let { assertEquals("Over", it.str("profileName")); assertEquals(255, it.obj("primary").obj("outlineColor").int("r")) }
        // nonsense from a pasted code never becomes a broken document
        ask("sendAim", "aim" to obj("" to obj(), "P" to obj("c" to 8, "u" to "javascript", "0l" to 1e300, "0a" to -4, "t" to "x"), "A" to obj(), "S" to obj(), "k" to obj("P" to "zz")), "name" to "x".repeat(200) /* the game itself makes names of 38 */, "at" to 0, "was" to "Over")
        GameSettings.aims(riot.game)!!.arr("profiles").single().let { assertEquals(100, it.str("profileName")!!.length); assertEquals(listOf(100.0, 0.0), listOf("lineLength", "opacity").map { k -> it.obj("primary").obj("innerLines").prim(k)!!.content.toDouble() }); assertEquals("the color stays", 255, it.obj("primary").obj("color").int("g")) }

        // an account that never saved a crosshair, and one that never opened the game
        riot.game = JsonObject(riot.game + ("stringSettings" to JsonArray(emptyList()))); assertEquals("aim_none", error("aims")); assertEquals("aim_none", error("sendAim", "aim" to spec, "name" to "x", "at" to -1))
        // each account has its own permission
        runBlocking { app.call("account.add", obj("service" to "valorant")) }
        assertEquals("aim_consent", runCatching { runBlocking { app.call("valorant.aims", obj("account" to "2")) } }.exceptionOrNull()?.message)
    }

    @Test fun `an account Riot asks to sign in again says so`() {
        signIn(); riot.gameLogin = false
        runBlocking { app.call("settings.set", obj("valorant" to obj("aim" to true))) }
        assertEquals("aim_login", runCatching { ask("aims") }.exceptionOrNull()?.message); assertTrue("the account stays", v.bool("loggedIn")!!)
    }

    @Test fun `the guide has the places of each map`() {
        signIn()
        val guide = ask("guide")
        assertEquals("""["A Tree",0.7,0.5]""", guide.arr("map").single().arr("places").single().toString())
        assertEquals(listOf("Jett", "Omen"), guide.arr("agent").map { it.str("name") }); assertEquals("Ghost", guide.arr("gun").first().str("name"))
    }

    @Test fun `keeps every shop it saw`() {
        signIn()
        riot.seconds = 90_000 // the next day
        app.valorant.refresh(force = true)
        waitFor("two days") { v.int("days") == 2 && v.arr("busy").isEmpty() }
        val past = ask("past")
        assertEquals(listOf(listOf("Skin a", "Skin b"), listOf("Skin a", "Skin b")), past.arr("days").map { it.arr("items").map { x -> x.str("name") } })
        assertEquals("newest first", past.arr("days").map { it.str("day")!! }.sortedDescending(), past.arr("days").map { it.str("day") })
        assertEquals("one week, looked at twice", listOf("Buddy"), past.arr("weeks").single().arr("items").map { it.str("name") })
        assertEquals(listOf(2, 2), past.arr("skins").map { it.int("times") }); assertEquals(past.arr("days").first().str("day"), past.arr("skins").first().str("last"))
    }

    @Test fun `adds up the career and reads a match round by round`() {
        signIn()
        val all = ask("stats", "queue" to "")
        assertEquals("the one without details doesn't count", listOf("2", "2", "40", "1", "25", "2", "true"), listOf("games", "won", "kills", "best", "headshots", "streak", "winning").map { if (it == "best") all.obj("best").str("round") else all.str(it) })
        assertEquals("the first kill of a round; the spike is nobody's", listOf(4, 0), listOf("firsts", "firstDeaths").map { all.int(it) })
        assertEquals(listOf("Vandal" to 2, "ability" to 2), all.arr("weapons").map { it.str("name")!!.ifEmpty { it.str("kind")!! } to it.int("kills")!! })
        assertEquals(listOf("Jett" to 2), all.arr("agents").map { it.str("name") to it.int("games") })
        assertEquals(3, all.arr("matches").size); assertEquals(0, ask("stats", "queue" to "swiftplay").int("games"))
        assertEquals("a duo", 2, all.arr("matches").first().int("party"))
        val acts = v.obj("rank").arr("acts")
        assertEquals(listOf("2026 // ATO VI" to "PLATINA 2", "2021" to "IMORTAL 1"), acts.map { it.str("name")!!.let { n -> if (n == "ATO I") "2021" else n } to it.obj("rank").str("name") })
        assertEquals(9, acts.first().arr("colors").size)

        val match = ask("match", "id" to "m1")
        val first = match.arr("play")[0]; val second = match.arr("play")[1]
        assertEquals(listOf("elimination", "clutch", "[3900,800]"), listOf(first.str("how"), first.str("special"), first.arr("value").toString()))
        assertEquals("killer, victim and where, turned to the picture's axes", listOf("0", "2", "[0.7,0.5]", "Vandal"), first.arr("events").single().let { listOf(it.str("killer"), it.str("victim"), it.arr("at").toString(), it.obj("with").str("name")) })
        assertEquals("[[0,0.5,0.6]]", first.arr("events").single().arr("people").toString())
        assertEquals("in order, with the spike", listOf("5 kill", "30 plant", "40 spike"), second.arr("events").map { "${it.str("t")} ${if (it.str("planter") != null) "plant" else it.obj("with").str("kind")!!.ifEmpty { "kill" }}" })
        assertTrue(second.obj("mine").bool("died")!!); assertEquals("A", second.str("site"))
        assertEquals(listOf(Triple(2, 2, 0)), match.arr("duels").map { Triple(it.int("i"), it.int("kills"), it.int("deaths")) })
        assertEquals(listOf(1, 1), match.arr("teams")[0].arr("players").map { it.int("party") })

        assertEquals("one more, further back", "1", ask("older").toString()); assertEquals(4, ask("stats", "queue" to "").arr("matches").size)
        assertEquals("nothing left", "0", ask("older").toString())
    }

    private fun ask(method: String, vararg args: Pair<String, Any?>) = runBlocking { app.call("valorant.$method", obj(*args)) }
    private fun gun(id: String) = riot.loadout.arr("Guns").first { it.str("ID") == id }

    @Test fun `changes what is worn and leaves alone what it doesn't know`() {
        signIn()
        assertEquals("the game's order", listOf("Ghost", "Vandal", "Melee"), v.obj("loadout").arr("guns").map { it.str("weapon") })
        assertEquals("Buddy", v.obj("loadout").arr("guns")[1].obj("buddy").str("name"))
        assertEquals("https://x/wide.png", v.str("card"))
        val vandals = ask("gear", "place" to "vandal-gun") as JsonArray
        assertEquals("the standard look and the owned ones", listOf("std", "b"), vandals.map { it.str("id") })
        assertEquals(listOf(true, true), vandals[1].arr("levels").map { it.bool("own") }); assertEquals(listOf(true, false), vandals[0].arr("chromas").map { it.bool("own") })
        assertEquals(2 to 1, (ask("gear", "place" to "buddy") as JsonArray).single().let { it.int("copies") to it.int("free") })
        assertEquals("a kind Riot says nothing about doesn't hide the rest", listOf("spr-1", "spr-2"), (ask("gear", "place" to "expression") as JsonArray).map { it.str("id") })

        val before = riot.loadout
        ask("equip", "weapon" to "vandal-gun", "skin" to "b", "level" to "b-l2", "chroma" to "b-c2")
        assertEquals(listOf("b", "b-l2", "b-c2", "copy-1", "3"), listOf("SkinID", "SkinLevelID", "ChromaID", "CharmInstanceID", "Mastery").map { gun("vandal-gun").str(it) })
        assertEquals("everything else goes back as it came", JsonObject(before - "Guns"), JsonObject(riot.worn.last() - "Guns"))
        assertEquals("Skin b", v.obj("loadout").arr("guns")[1].str("name"))
        ask("equip", "weapon" to "ghost", "buddy" to "bud-l1")
        assertEquals("the copy nobody uses", "copy-2" to "bud", gun("ghost").str("CharmInstanceID") to gun("ghost").str("CharmID"))
        ask("equip", "weapon" to "ghost", "buddy" to "")
        assertNull(gun("ghost").str("CharmInstanceID"))
        ask("equip", "slot" to 1, "item" to "spr-2"); ask("equip", "card" to "card-2"); ask("equip", "title" to "title-1")
        assertEquals(listOf("spr-1", "spr-2"), riot.loadout.arr("ActiveExpressions").map { it.str("AssetID") })
        assertEquals("Clutch" to true, v.str("title") to riot.loadout.obj("Identity").bool("HideAccountLevel"))
        val sent = riot.worn.size
        ask("equip", "title" to "title-1")
        assertEquals("nothing to change, nothing sent", sent, riot.worn.size)
        assertEquals(true, v.obj("loadout").bool("canUndo"))
        ask("undo")
        assertEquals("title-0" to false, riot.loadout.obj("Identity").str("PlayerTitleID") to v.obj("loadout").bool("canUndo"))
    }

    @Test fun `wears only what is owned and tells when Riot says no`() {
        signIn()
        fun problem(vararg args: Pair<String, Any?>) = runCatching { ask("equip", *args) }.exceptionOrNull()?.message
        assertEquals("equip_missing", problem("weapon" to "vandal-gun", "skin" to "a", "level" to "a-l1", "chroma" to "a-c1"))
        assertEquals("equip_missing", problem("weapon" to "vandal-gun", "skin" to "std", "level" to "std-l1", "chroma" to "std-c2"))
        assertEquals("equip_missing", problem("card" to "card-9"))
        assertEquals(0, riot.worn.size)
        riot.wearing = "refused"; assertEquals("equip_refused", problem("card" to "card-2"))
        riot.wearing = "ignored"; assertEquals("equip_refused", problem("card" to "card-2"))
        assertEquals("shows what Riot has", "Card 1", v.obj("loadout").obj("card").str("name"))
    }

    @Test fun `presets come back, without what is gone, and survive signing in again`() {
        signIn()
        ask("equip", "weapon" to "vandal-gun", "skin" to "b", "level" to "b-l1", "chroma" to "b-c1")
        ask("savePreset", "name" to " Ranked ")
        fun preset() = v.obj("loadout").arr("presets").single()
        val id = preset().str("id")!!
        assertEquals("Ranked" to true, preset().str("name") to preset().bool("on"))
        // in the game: another skin, another card, and the buddy moved to the other gun
        riot.loadout = Arsenal.identity(Arsenal.buddy(Arsenal.buddy(Arsenal.skin(riot.loadout, "vandal-gun", "std", "std-l1", "std-c1"), "vandal-gun", "", "", emptyList()), "ghost", "bud-l1", "bud", listOf("copy-1")), "PlayerCardID", "card-2")
        ask("usePreset", "id" to id)
        assertEquals(listOf("b", "copy-1", null, "card-1"), listOf(gun("vandal-gun").str("SkinID"), gun("vandal-gun").str("CharmInstanceID"), gun("ghost").str("CharmInstanceID"), riot.loadout.obj("Identity").str("PlayerCardID")))
        assertTrue(preset().bool("on")!!)
        // a skin that was refunded stays off; the rest of the preset goes on
        val now = Arsenal.identity(Arsenal.skin(riot.loadout, "vandal-gun", "std", "std-l1", "std-c1"), "PlayerCardID", "card-2")
        val rest = Arsenal.restore(now, riot.loadout, Items(buddies = mapOf("copy-1" to "bud-l1"), cards = setOf("card-1")), setOf("std-l1", "std-c1"))
        assertEquals(listOf("std", "card-1"), listOf(rest.arr("Guns")[0].str("SkinID"), rest.obj("Identity").str("PlayerCardID")))
        assertEquals("nothing of that rarity", "equip_none", runCatching { ask("shuffle", "tiers" to listOf("none")) }.exceptionOrNull()?.message)
        ask("shuffle")
        assertEquals("only weapons with owned skins change", listOf("b", "gstd", "k"), riot.loadout.arr("Guns").map { it.str("SkinID") })
        browser.signedIn = false; riot.tokens = 7; app.valorant.refresh(force = true)
        waitFor("signed out") { v.bool("loggedIn") == false }
        browser.signedIn = true; riot.tokens = 8
        assertTrue(runBlocking { app.signIn("valorant", "https://playvalorant.com/opt_in#access_token=token-8&id_token=id&expires_in=3600", "") })
        assertEquals("Ranked", preset().str("name")); assertEquals(1, v.int("days"))
        ask("renamePreset", "id" to id, "name" to "Fun"); assertEquals("Fun", preset().str("name"))
        ask("deletePreset", "id" to id); assertEquals(0, v.obj("loadout").arr("presets").size)
    }

    @Test fun `the same Riot account can't be added twice`() {
        signIn()
        val id = runBlocking { app.call("account.add", obj("service" to "valorant")) }.toString().trim('"')
        assertEquals("2", id)
        val again = runCatching { runBlocking { app.signIn("valorant@2", "https://playvalorant.com/opt_in#access_token=token-1&id_token=id&expires_in=3600", "") } }
        assertTrue(again.exceptionOrNull() is SameAccount)
        assertEquals(false, app.look("valorant@2").bool("loggedIn")); assertEquals(true, v.bool("loggedIn"))
    }

    @Test fun `renews the session with the browser's cookies and keeps the new ones`() {
        signIn()
        riot.tokens = 7 // Riot forgot the token we have
        val before = riot.requests.count { it == "GET /authorize" }
        app.valorant.refresh(force = true)
        waitFor("one renewal for everybody") { riot.requests.count { it == "GET /authorize" } == before + 1 && v.arr("busy").isEmpty() }
        assertEquals("ssid=8; Path=/; Secure", browser.kept.last())
        assertNull(v.str("problem"))
    }

    @Test fun `says when the session is over`() {
        signIn()
        browser.signedIn = false; riot.tokens = 7
        app.valorant.refresh(force = true)
        waitFor("signed out") { v.str("problem") == "signed_out" && v.bool("loggedIn") == false }
        assertEquals(1, platform.events.count { it.kind == "signed_out" })
    }

    @Test fun `takes the tokens only from Riot's own address`() {
        assertNull(RiotSession.fragment("https://evil.example/#access_token=x"))
        assertNull(RiotSession.fragment("https://playvalorant.com/opt_in#error=login_required"))
        assertEquals("a+b", RiotSession.fragment("https://playvalorant.com/opt_in#access_token=a%2Bb&id_token=i")!!["access_token"])
    }
}
