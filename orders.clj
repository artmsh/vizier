(ns orders
  "Part 2: reads from GameCore_Tuner, orders through InGame, and an end_turn that waits."
  (:require [tuner :as t] [clojure.string :as str]))

(def P "local p = Players[Game.GetLocalPlayer()] ")

(defn plain-error
  "HavokScript echoes the chunk and a traceback; the agent needs one line. Chunks
  longer than ~480 bytes are cut to `...` and the `:1: ` after them loses its
  separators, so the regex tolerates `]:1no plot` as well as `]:1: no plot`."
  [msg]
  (-> msg
      (str/replace #"(?s)^\w+ Error: \[string \".*?\"\]:?\d+:? ?" "")
      (str/replace #"(?s)\s*stack traceback:.*$" "")
      str/trim))

(defn lua! [c state code]
  (let [{:keys [out error]} (t/run! c state code)]
    (if error (throw (ex-info (plain-error error) {:out out})) out)))

(defn blocker [c]
  (first (lua! c "InGame" (str P "local b = NotificationManager.GetFirstEndTurnBlocking(p:GetID()) for k,v in pairs(EndTurnBlockingTypes) do if v == b then print(k) end end"))))

(defn turn [c]
  (let [[turn active] (str/split (first (lua! c "GameCore_Tuner" "print(Game.GetCurrentGameTurn(), Players[Game.GetLocalPlayer()]:IsTurnActive())")) #"\t")]
    [(Long/parseLong turn) (= active "true")]))

(def engine-holders
  "Every InGame context that calls UI.ReferenceCurrentEvent, which parks the
  engine's event queue (and with it the AI's turn) until the popup releases it."
  ["/TutorialUIRoot/AdvisorPopup" "/InGame/DiplomacyActionView" "/InGame/NaturalWonderPopup"
   "/InGame/WonderBuiltPopup" "/InGame/EraCompletePopup" "/InGame/ProjectBuiltPopup"])

(defn holder
  "The first engine-holding popup that is visible, by context id, or nil."
  [c]
  (let [names (str "{" (str/join "," (map #(str "'" % "'") engine-holders)) "}")]
    (first (lua! c "InGame" (str "for _,n in ipairs(" names ") do local ctx = ContextPtr:LookUpControl(n) if ctx and not ctx:IsHidden() then print(ctx:GetID()) break end end")))))

(def tools
  [{:name "units"
    :description "The human player's units: id, type, x, y, moves left / max, fortify turns. Read from the simulation, so it reflects orders that have already been applied."
    :inputSchema {:type "object" :properties {}}
    :run (fn [c _] (str/join "\n" (lua! c "GameCore_Tuner" (str P "for i,u in p:GetUnits():Members() do print(u:GetID(), GameInfo.Units[u:GetType()].UnitType, u:GetX(), u:GetY(), u:GetMovesRemaining() .. '/' .. u:GetMaxMoves(), 'fortified', u:GetFortifyTurns()) end"))))}
   {:name "cities"
    :description "The human player's cities: id, name, x, y, population, what is in production and turns left."
    :inputSchema {:type "object" :properties {}}
    :run (fn [c _] (str/join "\n" (lua! c "InGame" (str P "for i,city in p:GetCities():Members() do local q = city:GetBuildQueue() local h = q:GetCurrentProductionTypeHash() local item = (GameInfo.Units[h] and GameInfo.Units[h].UnitType) or (GameInfo.Buildings[h] and GameInfo.Buildings[h].BuildingType) or (GameInfo.Districts[h] and GameInfo.Districts[h].DistrictType) or 'NOTHING' local turns = q:GetTurnsLeft() if turns < 0 then item = 'NOTHING (queue empty)' end print(city:GetID(), Locale.Lookup(city:GetName()), city:GetX(), city:GetY(), 'pop', city:GetPopulation(), 'building', item, 'turns', turns) end"))))}
   {:name "move_unit"
    :description "Order a unit to move to plot (x, y). Returns at once; the move is applied by the simulation a moment later, so read units again to confirm."
    :inputSchema {:type "object" :properties {:unit_id {:type "integer"} :x {:type "integer"} :y {:type "integer"}} :required ["unit_id" "x" "y"]}
    :run (fn [c {:keys [unit_id x y]}]
           (first (lua! c "InGame" (str P "local u = p:GetUnits():FindID(" unit_id ") if not u then error('no unit " unit_id "') end if not Map.IsPlot(" x ", " y ") then error('no plot " x "," y " on this map') end local t = {} t[UnitOperationTypes.PARAM_X] = " x " t[UnitOperationTypes.PARAM_Y] = " y " if not UnitManager.CanStartOperation(u, UnitOperationTypes.MOVE_TO, nil, t) then error('unit " unit_id " cannot move to " x "," y "') end UnitManager.RequestOperation(u, UnitOperationTypes.MOVE_TO, t) print('move requested for unit " unit_id " to " x "," y "')"))))}
   {:name "unit_operation"
    :description "Give a unit a named operation: UNITOPERATION_FORTIFY, UNITOPERATION_SKIP_TURN or UNITOPERATION_SLEEP."
    :inputSchema {:type "object" :properties {:unit_id {:type "integer"} :operation {:type "string"}} :required ["unit_id" "operation"]}
    :run (fn [c {:keys [unit_id operation]}]
           (first (lua! c "InGame" (str P "local u = p:GetUnits():FindID(" unit_id ") local row = GameInfo.UnitOperations['" operation "'] if not (u and row) then error('no such unit or operation') end if not UnitManager.CanStartOperation(u, row.Hash, nil, true) then error('unit " unit_id " cannot " operation "') end UnitManager.RequestOperation(u, row.Hash) print('" operation " requested for unit " unit_id "')"))))}
   {:name "set_production"
    :description "Set what a city builds next, by type name: UNIT_SCOUT, BUILDING_MONUMENT, DISTRICT_CAMPUS and so on."
    :inputSchema {:type "object" :properties {:city_id {:type "integer"} :item {:type "string"}} :required ["city_id" "item"]}
    :run (fn [c {:keys [city_id item]}]
           (first (lua! c "InGame" (str P "local city = p:GetCities():FindID(" city_id ") if not city then error('no city " city_id "') end local t = {} t[CityOperationTypes.PARAM_INSERT_MODE] = CityOperationTypes.VALUE_EXCLUSIVE if GameInfo.Units['" item "'] then t[CityOperationTypes.PARAM_UNIT_TYPE] = GameInfo.Units['" item "'].Hash elseif GameInfo.Buildings['" item "'] then t[CityOperationTypes.PARAM_BUILDING_TYPE] = GameInfo.Buildings['" item "'].Hash elseif GameInfo.Districts['" item "'] then t[CityOperationTypes.PARAM_DISTRICT_TYPE] = GameInfo.Districts['" item "'].Hash else error('unknown item " item "') end if not CityManager.CanStartOperation(city, CityOperationTypes.BUILD, t) then error('city " city_id " cannot build " item " now') end CityManager.RequestOperation(city, CityOperationTypes.BUILD, t) print('production " item " requested for city " city_id "')"))))}
   {:name "set_research"
    :description "Choose the current technology and/or civic by type name, e.g. TECH_MINING, CIVIC_CODE_OF_LAWS."
    :inputSchema {:type "object" :properties {:tech {:type "string"} :civic {:type "string"}}}
    :run (fn [c {:keys [tech civic]}]
           (str/join "\n" (lua! c "InGame" (str P
             (when tech (str "local t = {} t[PlayerOperations.PARAM_TECH_TYPE] = GameInfo.Technologies['" tech "'].Hash t[PlayerOperations.PARAM_INSERT_MODE] = PlayerOperations.VALUE_EXCLUSIVE UI.RequestPlayerOperation(p:GetID(), PlayerOperations.RESEARCH, t) print('research " tech " requested') "))
             (when civic (str "local c = {} c[PlayerOperations.PARAM_CIVIC_TYPE] = GameInfo.Civics['" civic "'].Hash c[PlayerOperations.PARAM_INSERT_MODE] = PlayerOperations.VALUE_EXCLUSIVE UI.RequestPlayerOperation(p:GetID(), PlayerOperations.PROGRESS_CIVIC, c) print('civic " civic " requested') "))))))}
   {:name "end_turn"
    :description "End the human's turn if nothing blocks it, then wait for the AI turns and return the new turn number. If something blocks, returns the blocker's name instead of ending the turn. If a popup holds the engine mid-wait (the tutorial advisor), it is lowered and the wait continues."
    :inputSchema {:type "object" :properties {}}
    :run (fn [c _]
           (let [b (blocker c)]
             (when-not (= b "NO_ENDTURN_BLOCKING") (throw (ex-info (str "turn blocked: " b) {})))
             (let [[start _] (turn c) t0 (System/currentTimeMillis)]
               (lua! c "InGame" "UI.RequestAction(ActionTypes.ACTION_ENDTURN)")
               (loop [i 1 notes []]
                 (Thread/sleep 500)
                 (let [[now active] (turn c)]
                   (cond (and (> now start) active)
                         (str "turn " start " -> " now " in " (- (System/currentTimeMillis) t0) " ms"
                              (when (seq notes) (str " (" (str/join "; " notes) ")")))

                         (> i 240) (throw (ex-info (str "turn " start " still not over after 120 s" (when (seq notes) (str "; " (str/join "; " notes)))) {}))

                         (zero? (mod i 20))
                         (let [held (holder c)]
                           (cond (nil? held) (recur (inc i) notes)
                                 (= held "AdvisorPopup") (do (lua! c "InGame" "LuaEvents.TutorialUIRoot_AdvisorLower()")
                                                             (recur (inc i) (conj notes (str "lowered AdvisorPopup after " (/ i 2) " s"))))
                                 :else (throw (ex-info (str "engine held by " held " after " (/ i 2) " s; close it, then call end_turn again") {}))))

                         :else (recur (inc i) notes)))))))}])
