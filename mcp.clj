(ns mcp
  "vizier as an MCP server over stdio. tools.agents.mcp speaks the protocol; this file is the tools."
  (:require [tuner :as t]
            [orders]
            [hud]
            [game :refer [with-game]]
            [clojure.string :as str]
            [clojure.walk :as walk]
            [tools.agents.mcp :as m]
            [tools.agents.mcp.server :as server]
            [tools.agents.mcp.stdio :as stdio]))

(defn log [& xs] (binding [*out* *err*] (apply println "vizier:" xs)))

(def status-lua
  "local p = Players[Game.GetLocalPlayer()]
   local cfg = PlayerConfigurations[p:GetID()]
   local turn = Game.GetCurrentGameTurn()
   print('turn', turn, Calendar.MakeYearStr(turn))
   print('leader', Locale.Lookup(cfg:GetLeaderName()), Locale.Lookup(cfg:GetCivilizationShortDescription()))
   print('gold', math.floor(p:GetTreasury():GetGoldBalance()), 'per turn', p:GetTreasury():GetGoldYield() - p:GetTreasury():GetTotalMaintenance())
   print('science', p:GetTechs():GetScienceYield(), 'culture', p:GetCulture():GetCultureYield(), 'faith', p:GetReligion():GetFaithBalance())
   print('cities', p:GetCities():GetCount(), 'units', p:GetUnits():GetCount())
   print('turn active', p:IsTurnActive(), 'blocker', NotificationManager.GetFirstEndTurnBlocking(p:GetID()))")

(def tools
  [{:name "lua"
    :description "Run Lua in a named state (FrontEnd at the menu; InGame or GameCore_Tuner in a game) and return what it print()s. Use print(), not return."
    :inputSchema {:type "object"
                  :properties {:state {:type "string" :description "Lua state name, e.g. InGame"}
                               :code  {:type "string" :description "Lua source"}}
                  :required ["state" "code"]}
    :run (fn [{:keys [state code]}]
           (with-game (fn [c] (let [{:keys [out error]} (t/run! c state code)]
                                (if error (throw (ex-info error {:out out})) (str/join "\n" out))))))}
   {:name "game_status"
    :description "Turn, year, leader, treasury, yields, city and unit counts, and whether the human's turn is active. Needs a loaded game."
    :inputSchema {:type "object" :properties {}}
    :run (fn [_] (with-game (fn [c] (let [{:keys [out error]} (t/run! c "InGame" status-lua)]
                                       (if error (throw (ex-info error {})) (str/join "\n" out))))))}
   ; Write the third one, lua_states, the same way: an empty properties map, a description that says the indices shift, and a :run that calls t/states! inside with-game and returns one index<TAB>name line per state. Put it first in the vector; the checkpoint below expects it.
   {:name "lua_states"
    :description "List the Lua states available in the game, one line per state."
    :inputSchema {:type "object" :properties {}}
    :run (fn [_]
          (with-game
            (fn [c]
              (str/join "\n" (map (fn [[i n]] (str i "\t" n)) (t/states! c))))))}])

(def all-tools
  (into tools (map (fn [tool] (update tool :run (fn [run] (fn [args] (with-game #(run % args))))))) (concat orders/tools hud/tools)))

(defn descriptor
  "A vizier tool as tools.agents.mcp registers one: the schema string-keyed, and a handler
   that hands :run keyword arguments and turns its exception into an isError result in its own words."
  [{:keys [name description inputSchema run]}]
  {:name name
   :description description
   :input-schema (walk/stringify-keys inputSchema)
   :handler (fn [_ctx arguments]
              (try (m/tool-result (run (walk/keywordize-keys arguments)))
                   (catch Exception e (m/tool-error (str (ex-message e))))))})

(def srv (server/server {:name "vizier" :version "0.1.0" :tools (mapv descriptor all-tools)}))

(defn -main [& _]
  (log "starting")
  (try (log "HUD at" (hud/serve! with-game))
       (catch Exception e (log "HUD not started:" (.getMessage e))))
  (stdio/serve! srv {:legacy-handshake? true})
  ;; The HUD's server threads would outlive stdin and keep the game's only tuner socket.
  (System/exit 0))
