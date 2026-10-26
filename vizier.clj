(ns vizier
  "Command line: bb -m vizier [--port N] app | states | lua <state> <code>"
  (:require [tuner :as t] [clojure.string :as str]))

(defn- parse-port
  "Split a leading `--port N` off the arguments. Returns [port-or-nil rest]."
  [[a b & more :as args]]
  (if (= a "--port") [(parse-long b) more] [nil args]))

(defn -main [& argv]
  (let [[port [cmd & args]] (parse-port argv)
        c (if port (t/connect :port port) (t/connect)) hs (t/handshake! c)]
    (case cmd
      "app"    (println (str/join " | " (:app hs)))
      "states" (doseq [[n i] (:states hs)] (println i n))
      "lua"    (let [[state code] args {:keys [out error]} (t/run! c state code)]
                 (doseq [l out] (println l))
                 (when error (binding [*out* *err*] (println "ERR" error)) (System/exit 1)))
      (binding [*out* *err*] (println "usage: bb -m vizier [--port N] app|states|lua <state> <code>") (System/exit 2)))))
