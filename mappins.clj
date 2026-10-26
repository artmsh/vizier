(ns mappins
  "Map tacks, and the yields the Detailed Map Tacks mod works out for them. The mod
   keeps one subject per plot, serialized under DMT_MapPinSubjects in the player's
   configuration; a tack placed through its popup fires LuaEvents.DMT_MapPinAdded,
   so placing one here does the same and then reads the subject back."
  (:require [orders :refer [lua!]] [clojure.string :as str] [tools.agents.schema :as schema]))

(defn lua-str [s] (str "'" (str/escape (str s) {\\ "\\\\" \' "\\'" \newline "\\n" \return "\\r"}) "'"))

(def pin-lua
  "Locals the tools share: the player's configuration, and pin(m), which prints a
   tack with its mod subject. Fields are id x y icon name, then SUBJECT and
   yield, why, can-place, why-not; or NOMOD when the mod has saved nothing yet."
  "local pid = Game.GetLocalPlayer() local cfg = PlayerConfigurations[pid]
   local function subjects() local s = cfg:GetValue('DMT_MapPinSubjects') if not s then return nil end local f = loadstring(s) return f and f() or {} end
   local function pin(m, all)
     local s = all and all[m:GetHexX() .. '_' .. m:GetHexY()]
     local head = m:GetID() .. '\\t' .. m:GetHexX() .. '\\t' .. m:GetHexY() .. '\\t' .. (m:GetIconName() or ''):gsub('^ICON_', '') .. '\\t' .. (m:GetName() or '')
     if not all then print(head .. '\\tNOMOD')
     elseif not s then print(head .. '\\tNONE')
     else print(head .. '\\tSUBJECT\\t' .. (s.YieldString or '') .. '\\t' .. (s.YieldToolTip or '') .. '\\t' .. tostring(s.CanPlace) .. '\\t' .. (s.CanPlaceToolTip or '')) end
   end ")

(defn plain
  "Game markup to text: `[ICON_Gold][COLOR:..]+5[ENDCOLOR]` reads `+5 Gold`, `[NEWLINE]` a `; `."
  [s]
  (-> s
      (str/replace #"\[COLOR:[^\]]*\]|\[ENDCOLOR\]" "")
      (str/replace #"\[ICON_(\w+)\]\s*([+-]?\d+(?:\.\d+)?)" "$2 $1 ")
      (str/replace #"\[ICON_\w+\]\s*" "")
      (str/replace #"\.?\[NEWLINE\]" "; ")
      (str/replace #"\s+" " ")
      (str/replace #"\.\s*$" "")
      str/trim))

(defn describe
  "One printed pin line as the agent reads it."
  [line]
  (let [[id x y icon nm tag yield why can-place why-not] (str/split line #"\t" -1)
        head (str "pin " id " at " x "," y " " icon (when (seq nm) (str " \"" nm "\"")))]
    (case tag
      "NOMOD" (str head ": no yield (Detailed Map Tacks is not loaded)")
      "NONE" (str head ": no yield (the mod does not rate this icon)")
      (str head ": " (if (str/blank? (plain yield)) "no adjacency bonus" (plain yield))
           (when-not (str/blank? (plain why)) (str " (" (plain why) ")"))
           (when (= can-place "false") (str "; cannot place: " (if (str/blank? (plain why-not)) "the mod says no" (plain why-not))))))))

(defn icon-key [icon] (str/replace (str/upper-case (str/trim icon)) #"^ICON_" ""))

(def tools
  [{:name "map_pins"
    :description "The human's map tacks: id, x, y, icon, name, and, with the Detailed Map Tacks mod, the adjacency yield it predicts for each and whether the district or improvement can go there."
    :inputSchema (schema/object)
    :run (fn [c _]
           (let [out (lua! c "InGame" (str pin-lua "local all = subjects() for _, m in pairs(cfg:GetMapPins()) do pin(m, all) end"))]
             (if (seq out) (str/join "\n" (map describe out)) "no map tacks")))}
   {:name "map_pin"
    :description "Put a map tack on plot (x, y), or change the one there, and return the yield Detailed Map Tacks predicts for it. icon is a district, improvement or wonder type: DISTRICT_CAMPUS, IMPROVEMENT_FARM, BUILDING_STONEHENGE, or a plain MAP_PIN_* icon. Tacks next to it are rated again, so try plots and keep the best."
    :inputSchema (schema/object {:x (schema/integer) :y (schema/integer)
                                 :icon (schema/string {"description" "DISTRICT_*, IMPROVEMENT_*, BUILDING_* (wonder) or MAP_PIN_*; ICON_ prefix optional"})
                                 :name (schema/string {"description" "label shown on the tack; keeps the current one if omitted"})}
                                [:x :y :icon])
    :run (fn [c {:keys [x y icon name]}]
           (let [k (icon-key icon)]
             (describe
               (first (lua! c "InGame"
                        (str pin-lua
                             "local k = " (lua-str k) "
                              if not Map.IsPlot(" x ", " y ") then error('no plot " x "," y " on this map') end
                              if not (GameInfo.Districts[k] or GameInfo.Improvements[k] or (GameInfo.Buildings[k] and GameInfo.Buildings[k].IsWonder) or k:match('^MAP_PIN_')) then error('unknown tack icon ' .. k .. ': use a DISTRICT_, IMPROVEMENT_, wonder BUILDING_ or MAP_PIN_ type') end
                              local m = cfg:GetMapPin(" x ", " y ")
                              m:SetIconName('ICON_' .. k) "
                             (when name (str "m:SetName(" (lua-str name) ") "))
                             "Network.BroadcastPlayerInfo()
                              LuaEvents.DMT_MapPinAdded(m)
                              pin(m, subjects())"))))))}
   {:name "remove_map_pin"
    :description "Remove the map tack on plot (x, y); Detailed Map Tacks rates the tacks next to it again."
    :inputSchema (schema/object {:x (schema/integer) :y (schema/integer)} [:x :y])
    :run (fn [c {:keys [x y]}]
           (first (lua! c "InGame"
                    (str pin-lua
                         "local m for _, p in pairs(cfg:GetMapPins()) do if p:GetHexX() == " x " and p:GetHexY() == " y " then m = p end end
                          if not m then error('no map tack at " x "," y "') end
                          LuaEvents.DMT_MapPinRemoved(m)
                          cfg:DeleteMapPin(m:GetID())
                          Network.BroadcastPlayerInfo()
                          print('removed map tack at " x "," y "')"))))}])
