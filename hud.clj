(ns hud
  "The cockpit: read-only snapshots of the local player's empire, as an MCP tool and as a live page.
  One Lua chunk reads every table in a single round trip and a single map scan. Civ's Lua has no
  JSON encoder, so each table comes back as one print: an @@name line, then tab-separated rows."
  (:require [orders :refer [lua!]]
            [game]
            [cheshire.core :as json]
            [clojure.string :as str]
            [clojure.java.io :as io]
            [org.httpkit.server :as http]
            [tools.agents.schema :as schema]))

(def PORT (or (some-> (System/getenv "VIZIER_HUD_PORT") parse-long) 4330)) ; Civ itself listens on 4319
(def URL (str "http://127.0.0.1:" PORT "/"))

(def columns
  "Table -> its columns, in the order the Lua below emits them."
  (array-map
   :status     [:turn :year :leader :civ :gold :gold_net :income :expenses :science :culture :faith :tourism :cities :units :tiles]
   :cities     [:id :name :capital :pop :x :y :food :production :gold :science :culture :faith :growth_turns :housing :amenities :amenities_needed :districts :tiles]
   :production [:city_id :city :kind :item :progress :cost :turns :per_turn :queued]
   :improvements [:x :y :city :improvement :resource :worked :pillaged :food :production :gold :science :culture :faith]
   :great_people [:type :name :points :per_turn]
   :strategic_resources [:type :name :x :y :owner :mine :city :quantity :improvement :pillaged]
   :units      [:id :type :name :x :y :hp :max_hp :moves :max_moves :level :class :combat :ranged :maintenance :charges :activity]
   :tiles      [:x :y :city :terrain :feature :resource :improvement :district :worked :pillaged :food :production :gold :science :culture :faith :appeal]
   :wonders    [:type :name :x :y :owner :mine]
   :expenses   [:category :gold]
   :ledger     [:seq :since :turn :delta :balance :cause :item :city]))

(def snapshot-lua
  (str orders/P
   "local me = p:GetID()
    local function r1(x) return math.floor(x * 10 + 0.5) / 10 end
    local function memo(t) local m = {} return function(i)
      if i == nil or i < 0 then return '' end
      local v = m[i] if v == nil then local r = t[i] v = r and Locale.Lookup(r.Name) or '' m[i] = v end return v end end
    local Y = {} for i, k in ipairs({'YIELD_FOOD', 'YIELD_PRODUCTION', 'YIELD_GOLD', 'YIELD_SCIENCE', 'YIELD_CULTURE', 'YIELD_FAITH'}) do Y[i] = GameInfo.Yields[k].Index end
    local function yields(o, f) local t = {} for i = 1, 6 do t[i] = f(o:GetYield(Y[i])) end return t end
    local KINDS = {{'building', 'Buildings', 'Building'}, {'district', 'Districts', 'District'}, {'unit', 'Units', 'Unit'}, {'project', 'Projects', 'Project'}}
    local function kind(h) for _, k in ipairs(KINDS) do local r = GameInfo[k[2]][h] if r then return k, r end end end

    local out
    local function section(name) if out then print(table.concat(out, string.char(10))) end out = {'@@' .. name} end
    local function row(...) local t = {} for i = 1, select('#', ...) do local v = select(i, ...)
      if type(v) == 'table' then for _, x in ipairs(v) do t[#t + 1] = tostring(x) end else t[#t + 1] = tostring(v) end end
      out[#out + 1] = table.concat(t, string.char(9)) end

    -- The game keeps no gold ledger, so one is kept in this Lua state from the first read on.
    -- It survives until the state reloads (a game load); `since` says when it began.
    if not VIZIER_LEDGER then
      VIZIER_LEDGER = { since = Game.GetCurrentGameTurn(), last = p:GetTreasury():GetGoldBalance(), rows = {} }
      local L = VIZIER_LEDGER
      Events.TreasuryChanged.Add(function(pl) if pl ~= me then return end
        local bal = Players[me]:GetTreasury():GetGoldBalance() local d = bal - L.last L.last = bal
        if math.abs(d) < 0.01 then return end
        local r = { turn = Game.GetCurrentGameTurn(), delta = d, balance = bal, cause = d < 0 and 'spend' or 'income' }
        if L.pending then r.cause, r.item, r.city = 'purchase', L.pending.item, L.pending.city L.pending = nil end
        table.insert(L.rows, r) end)
      Events.CityMadePurchase.Add(function(owner, cityID, x, y, ptype, otype) if owner ~= me then return end
        local c = Players[me]:GetCities():FindID(cityID) local _, it = kind(otype)
        local pend = { item = it and Locale.Lookup(it.Name) or tostring(otype), city = c and Locale.Lookup(c:GetName()) or '' }
        local last = L.rows[#L.rows]
        if last and last.cause == 'spend' and last.turn == Game.GetCurrentGameTurn() then last.cause, last.item, last.city = 'purchase', pend.item, pend.city
        else L.pending = pend end end)
    end

    local terrain, feature, resource, improvement, district =
      memo(GameInfo.Terrains), memo(GameInfo.Features), memo(GameInfo.Resources), memo(GameInfo.Improvements), memo(GameInfo.Districts)
    local cityName = {} for _, c in p:GetCities():Members() do cityName[c:GetID()] = Locale.Lookup(c:GetName()) end
    local vis, owned, tiles = PlayersVisibility[me], {}, 0
    local resources = p:GetResources()
    local wonders, improvements, strategics = {}, {}, {}
    section('tiles')
    for i = 0, Map.GetPlotCount() - 1 do local pl = Map.GetPlotByIndex(i) local o, f = pl:GetOwner(), pl:GetFeatureType()
      local ri = pl:GetResourceType() local res = ri >= 0 and GameInfo.Resources[ri]
      local resourceVisible = res and resources:IsResourceVisible(res.Hash)
      if o == me then local c = Cities.GetPlotPurchaseCity(pl) local cid = c and c:GetID()
        tiles = tiles + 1 if cid then owned[cid] = (owned[cid] or 0) + 1 end
        row(pl:GetX(), pl:GetY(), cid and cityName[cid] or '', terrain(pl:GetTerrainType()), feature(f), resourceVisible and resource(ri) or '',
          improvement(pl:GetImprovementType()), district(pl:GetDistrictType()), pl:GetWorkerCount() > 0, pl:IsImprovementPillaged(),
          yields(pl, function(v) return v end), pl:GetAppeal())
        local imp = GameInfo.Improvements[pl:GetImprovementType()]
        if imp and (imp.ImprovementType == 'IMPROVEMENT_MINE' or imp.ImprovementType == 'IMPROVEMENT_QUARRY') then
          improvements[#improvements + 1] = { pl:GetX(), pl:GetY(), cid and cityName[cid] or '', improvement(imp.Index),
            resourceVisible and resource(ri) or '', pl:GetWorkerCount() > 0, pl:IsImprovementPillaged(), yields(pl, r1) } end end
      -- Raw plot resources include deposits the player has not unlocked yet.
      if resourceVisible and res.ResourceClassType == 'RESOURCECLASS_STRATEGIC' and vis:IsRevealed(i) then
        local c = Cities.GetPlotPurchaseCity(pl)
        strategics[#strategics + 1] = { res.ResourceType, resource(ri), pl:GetX(), pl:GetY(),
          o >= 0 and Locale.Lookup(PlayerConfigurations[o]:GetCivilizationShortDescription()) or '', o == me,
          c and Locale.Lookup(c:GetName()) or '', pl:GetResourceCount(), improvement(pl:GetImprovementType()), pl:IsImprovementPillaged() } end
      if f >= 0 and GameInfo.Features[f].NaturalWonder and vis:IsRevealed(i) then
        wonders[#wonders + 1] = { GameInfo.Features[f].FeatureType, feature(f), pl:GetX(), pl:GetY(),
          o >= 0 and Locale.Lookup(PlayerConfigurations[o]:GetCivilizationShortDescription()) or '', o == me } end end

    section('wonders')
    for _, w in ipairs(wonders) do row(w) end

    section('improvements')
    for _, v in ipairs(improvements) do
      row(v[1], v[2], v[3], v[4], v[5], v[6], v[7], v[8]) end

    section('strategic_resources')
    for _, v in ipairs(strategics) do row(v) end

    section('great_people')
    local gp = p:GetGreatPeoplePoints()
    for cl in GameInfo.GreatPersonClasses() do
      row(cl.GreatPersonClassType, Locale.Lookup(cl.Name), r1(gp:GetPointsTotal(cl.Index)), r1(gp:GetPointsPerTurn(cl.Index))) end

    section('status')
    local t, turn, cfg = p:GetTreasury(), Game.GetCurrentGameTurn(), PlayerConfigurations[me]
    row(turn, Calendar.MakeYearStr(turn), Locale.Lookup(cfg:GetLeaderName()), Locale.Lookup(cfg:GetCivilizationShortDescription()),
      math.floor(t:GetGoldBalance()), r1(t:GetGoldYield() - t:GetTotalMaintenance()), r1(t:GetGoldYield()), r1(t:GetTotalMaintenance()),
      r1(p:GetTechs():GetScienceYield()), r1(p:GetCulture():GetCultureYield()), math.floor(p:GetReligion():GetFaithBalance()),
      r1(p:GetStats():GetTourism()), p:GetCities():GetCount(), p:GetUnits():GetCount(), tiles)

    section('cities')
    for _, c in p:GetCities():Members() do local g = c:GetGrowth()
      row(c:GetID(), cityName[c:GetID()], c:IsCapital(), c:GetPopulation(), c:GetX(), c:GetY(), yields(c, r1),
        g:GetTurnsUntilGrowth(), r1(g:GetHousing()), g:GetAmenities(), g:GetAmenitiesNeeded(),
        c:GetDistricts():GetNumDistricts(), owned[c:GetID()] or 0) end

    section('production')
    for _, c in p:GetCities():Members() do local q = c:GetBuildQueue() local k, r = kind(q:GetCurrentProductionTypeHash())
      local item, prog, cost, turns = 'Nothing', 0, 0, 0
      if r then local K = k[3]
        item, prog, turns = Locale.Lookup(r.Name), q['Get' .. K .. 'Progress'](q, r.Index), q:GetTurnsLeft(r[K .. 'Type'])
        local f = K == 'Unit' and q:GetCurrentProductionTypeModifier()
        cost = (f == MilitaryFormationTypes.CORPS_FORMATION and q:GetUnitCorpsCost(r.Index))
            or (f == MilitaryFormationTypes.ARMY_FORMATION and q:GetUnitArmyCost(r.Index))
            or q['Get' .. K .. 'Cost'](q, r.Index) end
      row(c:GetID(), cityName[c:GetID()], k and k[1] or '', item, r1(prog), r1(cost), turns, r1(q:GetProductionYield()), q:GetSize()) end

    section('units')
    local acts = {} for k, v in pairs(ActivityTypes) do acts[v] = k:gsub('^ACTIVITY_', '') end
    local disc = t:GetMaintDiscountPerUnit()
    for _, u in p:GetUnits():Members() do local d = GameInfo.Units[u:GetUnitType()]
      row(u:GetID(), d.UnitType, Locale.Lookup(u:GetName()), u:GetX(), u:GetY(), u:GetMaxDamage() - u:GetDamage(), u:GetMaxDamage(),
        u:GetMovesRemaining(), u:GetMaxMoves(), u:GetExperience():GetLevel(), (d.FormationClass:gsub('^FORMATION_CLASS_', '')),
        d.Combat, d.RangedCombat, math.max(0, UnitManager.GetUnitMaintenance(d.Hash) - disc), u:GetBuildCharges(), acts[UnitManager.GetActivityType(u)] or '') end

    section('expenses')
    local b, d, u, w = t:GetBuildingMaintenance(), t:GetDistrictMaintenance(), t:GetUnitMaintenance(), t:GetWMDMaintenance()
    row('Buildings', r1(b)) row('Districts', r1(d)) row('Units', r1(u)) row('WMD', r1(w)) row('Other', r1(t:GetTotalMaintenance() - b - d - u - w))

    section('ledger')
    for i, r in ipairs(VIZIER_LEDGER.rows) do row(i, VIZIER_LEDGER.since, r.turn, r1(r.delta), math.floor(r.balance), r.cause, r.item or '', r.city or '') end
    section('end')"))

(defn- cell [s]
  (cond (= s "true") true
        (= s "false") false
        (re-matches #"-?\d+" s) (parse-long s)
        (re-matches #"-?\d+\.\d+" s) (parse-double s)
        :else s))

(defn snapshot
  "Every table, as {table [row-map ...]}, plus :ms the read took."
  [c]
  (let [t0 (System/currentTimeMillis)
        lines (str/split-lines (str/join "\n" (lua! c "InGame" snapshot-lua)))]
    (-> (reduce (fn [[m table] line]
                  (if (str/starts-with? line "@@")
                    (let [t (keyword (subs line 2))] [(cond-> m (columns t) (assoc t [])) t])
                    [(update m table conj (zipmap (columns table) (map cell (str/split line #"\t" -1)))) table]))
                [{} nil] lines)
        first
        (assoc :ms (- (System/currentTimeMillis) t0)))))

(defn tsv [table rs]
  (let [cols (columns table)]
    (str/join "\n" (cons (str/join "\t" (map name cols))
                         (map (fn [r] (str/join "\t" (map #(get r % "") cols))) rs)))))

(def tools
  [{:name "dashboard"
    :description (str "Read-only empire tables for the local player, tab-separated with a header row. table is one of "
                      (str/join ", " (map name (keys columns)))
                      "; omit it for all. improvements lists owned mines and quarries; great_people gives points and points per turn by class; "
                      "strategic_resources lists revealed deposits of resources visible to the player (including owned deposits). "
                      "ledger logs gold changes only from the first read of this game session on. The same data is live at " URL)
    :inputSchema (schema/object {:table (schema/string {"enum" (mapv name (keys columns))})})
    :run (fn [c {:keys [table]}]
           (let [s (snapshot c)]
             (str/join "\n\n" (for [k (if table [(keyword table)] (keys columns))] (str "## " (name k) "\n" (tsv k (s k)))))))}])

;; Every open tab polls; within this window they share one read of the game.
(def cache (atom {:at 0 :data nil}))

(defn- cached-snapshot []
  (let [{:keys [at data]} @cache now (System/currentTimeMillis)]
    (if (and data (< (- now at) 2000))
      data
      (:data (reset! cache {:at now :data (game/with-game snapshot)})))))

(defn- respond [status type body]
  {:status status :headers {"Content-Type" type "Cache-Control" "no-store"} :body body})

(defn- handler [{:keys [uri]}]
  (case uri
    "/"          (respond 200 "text/html; charset=utf-8" (slurp (io/resource "hud.html")))
    "/data.json" (try (respond 200 "application/json" (json/generate-string (cached-snapshot)))
                      ;; 503 only when the game cannot be reached; a Lua failure is a 500 with its message.
                      (catch java.io.IOException e (respond 503 "application/json" (json/generate-string {:error (ex-message e)})))
                      (catch Exception e (respond 500 "application/json" (json/generate-string {:error (ex-message e)}))))
    (respond 404 "text/plain" "not found")))

(defn serve!
  "Start the page on PORT and return the server; throws if the port is taken."
  []
  (http/run-server handler {:port PORT :ip "127.0.0.1" :legacy-return-value? false}))

(defn stop! [server] @(http/server-stop! server))

(defn -main [& _]
  (serve!)
  (println "vizier HUD at" URL)
  @(promise))
