(ns game
  "The one tuner connection a process may hold: the game refuses a second client.
  tuner serializes each exchange on the connection, so callers on other threads (the HUD) share it."
  (:require [tuner :as t]))

;; Opened lazily and reopened if it dies.
(def conn (atom nil))

(defn game! []
  (locking conn
    (or @conn (reset! conn (doto (t/connect) t/handshake!)))))

(defn with-game
  "Only a dead socket forgets the connection; a Lua error is the tool's problem, not the wire's."
  [f]
  (let [c (game!)]
    (try (f c)
         (catch java.io.IOException e
           ;; Close it too: a forgotten but open socket keeps the game's only slot, and every reconnect is refused.
           (.close ^java.net.Socket (:socket c))
           (swap! conn #(if (identical? % c) nil %))
           (throw e)))))

(defn close! []
  (locking conn
    (when-let [c @conn] (.close ^java.net.Socket (:socket c)) (reset! conn nil))))
