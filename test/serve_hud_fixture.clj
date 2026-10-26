(require '[cheshire.core :as json] '[game] '[hud])

(let [snapshot (json/parse-string (slurp (first *command-line-args*)) true)]
  (with-redefs [game/with-game (fn [_] snapshot)]
    (hud/-main)))
