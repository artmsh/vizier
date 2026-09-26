(ns mcp
  "vizier as an MCP server over stdio: three tools, one JSON object per line."
  (:require [tuner :as t]
            [orders]
            [cheshire.core :as json]
            [clojure.string :as str]))

(def PROTOCOL "2025-06-18")

(defn log [& xs] (binding [*out* *err*] (apply println "vizier:" xs)))

;; One connection to the game, opened lazily and reopened if it dies.
(def conn (atom nil))

(defn game! []
  (or @conn
      (reset! conn (doto (t/connect) (as-> c (t/handshake! c))))))

(defn with-game
  "Only a dead socket forgets the connection; a Lua error is the tool's problem, not the wire's."
  [f]
  (try (f (game!))
       (catch java.io.IOException e
         (reset! conn nil)
         (throw e))))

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
  (into tools (map (fn [tool] (update tool :run (fn [run] (fn [args] (with-game #(run % args)))))) orders/tools)))

(def tool-by-name (into {} (map (juxt :name identity)) all-tools))

(defn result [id r] {:jsonrpc "2.0" :id id :result r})
(defn rpc-error [id code msg] {:jsonrpc "2.0" :id id :error {:code code :message msg}})
(defn text [s] {:content [{:type "text" :text s}]})

(defn handle [{:keys [id method params]}]
  (case method
    "initialize" (result id {:protocolVersion PROTOCOL
                             :capabilities {:tools {}}
                             :serverInfo {:name "vizier" :version "0.1.0"}})
    "notifications/initialized" nil
    "ping"       (result id {})
    "tools/list" (result id {:tools (mapv #(dissoc % :run) all-tools)})
    "tools/call" (let [{:keys [name arguments]} params]
                   (if-let [tool (tool-by-name name)]
                     (try (result id (text ((:run tool) arguments)))
                          (catch Exception e
                            (result id (assoc (text (str (.getMessage e))) :isError true))))
                     (rpc-error id -32602 (str "Unknown tool: " name))))
    (when id (rpc-error id -32601 (str "Method not found: " method)))))

(defn -main [& _]
  (log "starting")
  (doseq [line (line-seq (java.io.BufferedReader. *in*))
          :when (not (str/blank? line))]
    (let [msg (json/parse-string line true)]
      (when-let [reply (handle msg)]
        (println (json/generate-string reply))
        (flush)))))
