(ns hud-test
  (:require [babashka.process :as process]
            [cheshire.core :as json]
            [clojure.string :as str]
            [clojure.test :refer [deftest is run-tests]]
            [hud]
            [orders]))

(defn fixture-snapshot []
  (let [code (str (slurp "test/snapshot_fixture.lua") "\n" hud/snapshot-lua)
        {:keys [exit out err]} (process/shell {:in code :out :string :err :string :shutdown nil} "lua" "-")]
    (when-not (zero? exit) (throw (ex-info err {:exit exit})))
    (reduce (fn [table line]
              (if (str/starts-with? line "@@")
                (keyword (subs line 2))
                (let [cells (str/split line #"\t" -1)]
                  (when-not (= (count (hud/columns table)) (count cells))
                    (throw (ex-info "Wrong snapshot row width" {:table table :line line})))
                  (when (some #(or (= % "nil") (str/starts-with? % "table:")) cells)
                    (throw (ex-info "Invalid snapshot cell" {:table table :line line})))
                  table)))
            nil (str/split-lines out))
    ;; Run the real parser over output from the real Lua chunk.
    (with-redefs [orders/lua! (fn [& _] [out])]
      (hud/snapshot nil))))

(deftest snapshot-tables
  (let [s (fixture-snapshot)]
    (is (= (set (keys hud/columns)) (disj (set (keys s)) :ms)))
    (doseq [[table cols] hud/columns, row (get s table)]
      (is (= (set cols) (set (keys row))) (name table)))
    (is (= ["Mine localisée" "Carrière" "Mine localisée"] (mapv :improvement (:improvements s))))
    (is (= [true false false] (mapv :worked (:improvements s))))
    (is (= [false true false] (mapv :pillaged (:improvements s))))
    (is (every? true? (map == [3 1 3] (map :production (:improvements s)))))
    (is (= ["Capital" "Capital" "Capital"] (mapv :city (:improvements s))))
    (is (= ["Iron" "Stone" ""] (mapv :resource (:improvements s))))
    (is (= ["Iron" "Iron" "Horses"] (mapv :name (:strategic_resources s))))
    (is (= [true false false] (mapv :mine (:strategic_resources s))))
    (is (= ["Our civilization" "Other civilization" ""] (mapv :owner (:strategic_resources s))))
    (is (= [1 5 6] (mapv :x (:strategic_resources s))))
    (is (every? true? (map == [25.5 4 0] (map :points (:great_people s)))))
    (is (every? true? (map == [3.5 1 0] (map :per_turn (:great_people s)))))
    (is (not (str/includes? (hud/tsv :tiles (:tiles s)) "Uranium")))
    (is (str/starts-with? (hud/tsv :great_people (:great_people s)) "type\tname\tpoints\tper_turn\n"))))

(when (= *file* (System/getProperty "babashka.file"))
  (let [result (run-tests 'hud-test)]
    (when (pos? (+ (:fail result) (:error result))) (System/exit 1))
    (when-let [path (first *command-line-args*)]
      (spit path (json/generate-string (fixture-snapshot))))))
