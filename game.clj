(ns game
  "The one tuner connection a process may hold: the game refuses a second client."
  (:require [tuner :as t]))

;; Opened lazily and reopened if it dies. Callers on other threads (the HUD) share it under a lock.
(def conn (atom nil))

(defn game! []
  (or @conn
      (reset! conn (doto (t/connect) (as-> c (t/handshake! c))))))

(defn with-game
  "Only a dead socket forgets the connection; a Lua error is the tool's problem, not the wire's."
  [f]
  (locking conn
    (try (f (game!))
         (catch java.io.IOException e
           ;; Close it too: a forgotten but open socket keeps the game's only slot, and every reconnect is refused.
           (some-> @conn ^java.net.Socket (:socket) .close)
           (reset! conn nil)
           (throw e)))))
