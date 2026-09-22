(ns vizier
  "Command line: bb -m vizier app | states | lua <state> <code>"
  (:require [tuner :as t] [clojure.string :as str]))

(defn -main [cmd & args]
  (let [c (t/connect) hs (t/handshake! c)]
    (case cmd
      "app"    (println (str/join " | " (:app hs)))
      "states" (doseq [[n i] (:states hs)] (println i n))
      "lua"    (let [[state code] args {:keys [out error]} (t/run! c state code)]
                 (doseq [l out] (println l))
                 (when error (binding [*out* *err*] (println "ERR" error)) (System/exit 1)))
      (binding [*out* *err*] (println "usage: bb -m vizier app|states|lua <state> <code>") (System/exit 2)))))
