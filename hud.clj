(ns hud
  "The cockpit: read-only snapshots of the local player's empire, as MCP tools and as a live page.
  Every query prints one tab-separated row per record; Civ's Lua has no JSON encoder."
  (:require [orders :refer [lua!]]
            [game]
            [cheshire.core :as json]
            [clojure.string :as str]
            [clojure.java.io :as io]
            [org.httpkit.server :as http]))

(def PORT (or (some-> (System/getenv "VIZIER_HUD_PORT") parse-long) 4330)) ; Civ itself listens on 4319

(def P "local me = Game.GetLocalPlayer() local p = Players[me]
  local function nm(t, i) local r = i ~= nil and i >= 0 and t[i] return r and Locale.Lookup(r.Name) or '' end
  local function r1(x) return math.floor(x * 10 + 0.5) / 10 end ")

(def queries
  "table -> [columns lua]. Column names ending in ? are booleans, the rest numbers where they parse."
  {:status
   [[:turn :year :leader :civ :gold :gold_net :income :expenses :science :culture :faith :tourism :cities :units :tiles]
    "local t = p:GetTreasury() local turn = Game.GetCurrentGameTurn() local cfg = PlayerConfigurations[me]
     local tiles = 0 for i = 0, Map.GetPlotCount() - 1 do if Map.GetPlotByIndex(i):GetOwner() == me then tiles = tiles + 1 end end
     print(turn, Calendar.MakeYearStr(turn), Locale.Lookup(cfg:GetLeaderName()), Locale.Lookup(cfg:GetCivilizationShortDescription()),
       math.floor(t:GetGoldBalance()), r1(t:GetGoldYield() - t:GetTotalMaintenance()), r1(t:GetGoldYield()), r1(t:GetTotalMaintenance()),
       r1(p:GetTechs():GetScienceYield()), r1(p:GetCulture():GetCultureYield()), math.floor(p:GetReligion():GetFaithBalance()),
       r1(p:GetStats():GetTourism()), p:GetCities():GetCount(), p:GetUnits():GetCount(), tiles)"]

   :cities
   [[:id :name :capital? :pop :x :y :food :production :gold :science :culture :faith :growth_turns :housing :amenities :amenities_needed :districts :tiles]
    "local owned = {} for i = 0, Map.GetPlotCount() - 1 do local pl = Map.GetPlotByIndex(i)
       if pl:GetOwner() == me then local c = Cities.GetPlotPurchaseCity(pl) if c then owned[c:GetID()] = (owned[c:GetID()] or 0) + 1 end end end
     for _, c in p:GetCities():Members() do local g = c:GetGrowth() local y = function(k) return r1(c:GetYield(YieldTypes[k])) end
       print(c:GetID(), Locale.Lookup(c:GetName()), c:IsCapital(), c:GetPopulation(), c:GetX(), c:GetY(),
         y('FOOD'), y('PRODUCTION'), y('GOLD'), y('SCIENCE'), y('CULTURE'), y('FAITH'),
         g:GetTurnsUntilGrowth(), r1(g:GetHousing()), g:GetAmenities(), g:GetAmenitiesNeeded(),
         c:GetDistricts():GetNumDistricts(), owned[c:GetID()] or 0) end"]

   :production
   [[:city_id :city :kind :item :progress :cost :turns :per_turn :queued]
    "for _, c in p:GetCities():Members() do local q = c:GetBuildQueue() local h = q:GetCurrentProductionTypeHash()
       local kind, item, prog, cost, turns = '', 'Nothing', 0, 0, 0
       local b, d, u, j = GameInfo.Buildings[h], GameInfo.Districts[h], GameInfo.Units[h], GameInfo.Projects[h]
       if b then kind, item, prog, cost, turns = 'building', Locale.Lookup(b.Name), q:GetBuildingProgress(b.Index), q:GetBuildingCost(b.Index), q:GetTurnsLeft(b.BuildingType)
       elseif d then kind, item, prog, cost, turns = 'district', Locale.Lookup(d.Name), q:GetDistrictProgress(d.Index), q:GetDistrictCost(d.Index), q:GetTurnsLeft(d.DistrictType)
       elseif u then local f = q:GetCurrentProductionTypeModifier()
         cost = (f == MilitaryFormationTypes.CORPS_FORMATION and q:GetUnitCorpsCost(u.Index)) or (f == MilitaryFormationTypes.ARMY_FORMATION and q:GetUnitArmyCost(u.Index)) or q:GetUnitCost(u.Index)
         kind, item, prog, turns = 'unit', Locale.Lookup(u.Name), q:GetUnitProgress(u.Index), q:GetTurnsLeft(u.UnitType)
       elseif j then kind, item, prog, cost, turns = 'project', Locale.Lookup(j.Name), q:GetProjectProgress(j.Index), q:GetProjectCost(j.Index), q:GetTurnsLeft(j.ProjectType) end
       print(c:GetID(), Locale.Lookup(c:GetName()), kind, item, r1(prog), r1(cost), turns, r1(q:GetProductionYield()), q:GetSize()) end"]

   :units
   [[:id :type :name :x :y :hp :max_hp :moves :max_moves :level :class :combat :ranged :maintenance :charges :activity]
    "local acts = {} for k, v in pairs(ActivityTypes) do acts[v] = k:gsub('^ACTIVITY_', '') end
     local disc = p:GetTreasury():GetMaintDiscountPerUnit()
     for _, u in p:GetUnits():Members() do local d = GameInfo.Units[u:GetUnitType()]
       print(u:GetID(), d.UnitType, Locale.Lookup(u:GetName()), u:GetX(), u:GetY(), u:GetMaxDamage() - u:GetDamage(), u:GetMaxDamage(),
         u:GetMovesRemaining(), u:GetMaxMoves(), u:GetExperience():GetLevel(), (d.FormationClass:gsub('^FORMATION_CLASS_', '')),
         d.Combat, d.RangedCombat, math.max(0, UnitManager.GetUnitMaintenance(d.Hash) - disc), u:GetBuildCharges(), acts[UnitManager.GetActivityType(u)] or '') end"]

   :tiles
   [[:x :y :city :terrain :feature :resource :improvement :district :worked? :pillaged? :food :production :gold :science :culture :faith :appeal]
    "for i = 0, Map.GetPlotCount() - 1 do local pl = Map.GetPlotByIndex(i)
       if pl:GetOwner() == me then local c = Cities.GetPlotPurchaseCity(pl) local y = function(k) return pl:GetYield(GameInfo.Yields[k].Index) end
         print(pl:GetX(), pl:GetY(), c and Locale.Lookup(c:GetName()) or '', nm(GameInfo.Terrains, pl:GetTerrainType()), nm(GameInfo.Features, pl:GetFeatureType()),
           nm(GameInfo.Resources, pl:GetResourceType()), nm(GameInfo.Improvements, pl:GetImprovementType()), nm(GameInfo.Districts, pl:GetDistrictType()),
           pl:GetWorkerCount() > 0, pl:IsImprovementPillaged(),
           y('YIELD_FOOD'), y('YIELD_PRODUCTION'), y('YIELD_GOLD'), y('YIELD_SCIENCE'), y('YIELD_CULTURE'), y('YIELD_FAITH'), pl:GetAppeal()) end end"]

   :wonders
   [[:type :name :x :y :owner :mine?]
    "local vis = PlayersVisibility[me]
     for i = 0, Map.GetPlotCount() - 1 do local pl = Map.GetPlotByIndex(i) local f = pl:GetFeatureType()
       if f >= 0 and GameInfo.Features[f].NaturalWonder and vis:IsRevealed(i) then local o = pl:GetOwner()
         print(GameInfo.Features[f].FeatureType, Locale.Lookup(GameInfo.Features[f].Name), pl:GetX(), pl:GetY(),
           o >= 0 and Locale.Lookup(PlayerConfigurations[o]:GetCivilizationShortDescription()) or '', o == me) end end"]

   :expenses
   [[:category :gold]
    "local t = p:GetTreasury() local b, d, u, w = t:GetBuildingMaintenance(), t:GetDistrictMaintenance(), t:GetUnitMaintenance(), t:GetWMDMaintenance()
     print('Buildings', r1(b)) print('Districts', r1(d)) print('Units', r1(u)) print('WMD', r1(w))
     print('Other', r1(t:GetTotalMaintenance() - b - d - u - w))"]

   ;; The game keeps no ledger, so one is kept in the InGame Lua state from the first call on.
   ;; It survives until that state reloads (a game load); `since` says when it began.
   :ledger
   [[:seq :turn :delta :balance :cause :item :city]
    "if not VIZIER_LEDGER then
       VIZIER_LEDGER = { since = Game.GetCurrentGameTurn(), last = p:GetTreasury():GetGoldBalance(), rows = {} }
       local L = VIZIER_LEDGER
       local function item(h) for _, t in ipairs({'Units', 'Buildings', 'Districts', 'Projects'}) do local r = GameInfo[t][h] if r then return Locale.Lookup(r.Name) end end return tostring(h) end
       Events.TreasuryChanged.Add(function(pl) if pl ~= me then return end
         local bal = Players[me]:GetTreasury():GetGoldBalance() local d = bal - L.last L.last = bal
         if math.abs(d) < 0.01 then return end
         local r = { turn = Game.GetCurrentGameTurn(), delta = d, balance = bal, cause = d < 0 and 'spend' or 'income' }
         if L.pending then r.cause, r.item, r.city = 'purchase', L.pending.item, L.pending.city L.pending = nil end
         table.insert(L.rows, r) end)
       Events.CityMadePurchase.Add(function(owner, cityID, x, y, ptype, otype) if owner ~= me then return end
         local c = Players[me]:GetCities():FindID(cityID) local pend = { item = item(otype), city = c and Locale.Lookup(c:GetName()) or '' }
         local last = L.rows[#L.rows]
         if last and last.cause == 'spend' and last.turn == Game.GetCurrentGameTurn() then last.cause, last.item, last.city = 'purchase', pend.item, pend.city
         else L.pending = pend end end)
     end
     print('since', VIZIER_LEDGER.since)
     for i, r in ipairs(VIZIER_LEDGER.rows) do print(i, r.turn, r1(r.delta), math.floor(r.balance), r.cause, r.item or '', r.city or '') end"]})

(defn- cell [col s]
  (cond (str/ends-with? (name col) "?") (= s "true")
        (re-matches #"-?\d+" s) (parse-long s)
        (re-matches #"-?\d+\.\d+" s) (parse-double s)
        :else s))

(defn- rows [cols lines]
  (mapv #(let [vs (str/split % #"\t" -1)]
           (into {} (map (fn [k v] [(keyword (str/replace (name k) "?" "")) (cell k v)]) cols vs)))
        lines))

(defn query
  "One table as a vector of maps; :ledger also carries the turn its log began."
  [c table]
  (let [[cols lua] (queries table) out (lua! c "InGame" (str P lua))]
    (if (= table :ledger)
      (let [[since & more] out]
        {:since (some-> since (str/split #"\t") second parse-long) :rows (rows cols more)})
      (rows cols out))))

(defn snapshot [c]
  (let [t0 (System/currentTimeMillis)
        m  (into {} (map (fn [k] [k (query c k)])) (keys queries))]
    (assoc m :status (first (:status m)) :ms (- (System/currentTimeMillis) t0))))

(defn tsv [table rs]
  (let [rs (if (= table :ledger) (:rows rs) rs)
        cols (map #(keyword (str/replace (name %) "?" "")) (first (queries table)))]
    (str/join "\n" (cons (str/join "\t" (map name cols))
                         (map (fn [r] (str/join "\t" (map #(get r % "") cols))) rs)))))

(def tools
  [{:name "dashboard"
    :description (str "Read-only empire tables for the local player, tab-separated with a header row. table is one of "
                      (str/join ", " (map name (keys queries)))
                      "; omit it for all. ledger logs gold changes only from the first dashboard call of this game session on. The same data is live at http://127.0.0.1:" PORT "/")
    :inputSchema {:type "object" :properties {:table {:type "string" :enum (mapv name (keys queries))}}}
    :run (fn [c {:keys [table]}]
           (let [ks (if table [(keyword table)] (keys queries))]
             (str/join "\n\n" (for [k ks] (str "## " (name k) "\n" (tsv k (query c k)))))))}])

(defn- respond [status type body]
  {:status status :headers {"Content-Type" type "Cache-Control" "no-store"} :body body})

(defn handler [with-game]
  (fn [{:keys [uri]}]
    (case uri
      "/"          (respond 200 "text/html; charset=utf-8" (slurp (io/resource "hud.html")))
      "/data.json" (try (respond 200 "application/json" (json/generate-string (with-game snapshot)))
                        (catch Exception e (respond 503 "application/json" (json/generate-string {:error (.getMessage e)}))))
      (respond 404 "text/plain" "not found"))))

(defn serve!
  "Start the page on PORT; throws if the port is taken (another vizier already serves it)."
  [with-game]
  (http/run-server (handler with-game) {:port PORT :ip "127.0.0.1" :legacy-return-value? false})
  (str "http://127.0.0.1:" PORT "/"))

(defn -main [& _]
  (println "vizier HUD at" (serve! game/with-game))
  @(promise))
