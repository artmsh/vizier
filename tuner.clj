(ns tuner
  "A FireTuner client: the wire format Civilization VI's debug port speaks."
  (:require [clojure.string :as str])
  (:import [java.net Socket InetSocketAddress]
           [java.io DataInputStream DataOutputStream]
           [java.nio ByteBuffer ByteOrder]))

(def TAG_OUTPUT    -1)   ; game -> client: one line of print() output
(def TAG_HELP       1)
(def TAG_COMMAND    3)   ; client -> game: run Lua; game -> client: the ack
(def TAG_HANDSHAKE  4)   ; APP: and LSQ:

(defn connect
  "Open the tuner socket. The game closes and reopens its listener whenever a screen
   finishes loading, so a refused connection is retried for up to `retry-ms`."
  [& {:keys [host port timeout-ms retry-ms] :or {host "127.0.0.1" port 4318 timeout-ms 3000 retry-ms 15000}}]
  (let [deadline (+ (System/currentTimeMillis) retry-ms)]
    (loop []
      (let [s (Socket.)
            r (try (.connect s (InetSocketAddress. host port) timeout-ms) s
                   (catch java.net.ConnectException e
                     (if (< (System/currentTimeMillis) deadline) (do (Thread/sleep 500) nil) (throw e))))]
        (if-not r
          (recur)
          (do (.setSoTimeout s timeout-ms)
              {:socket s
               :in  (DataInputStream. (.getInputStream s))
               :out (DataOutputStream. (.getOutputStream s))
               :stray (atom [])}))))))

(defn- header [len tag]
  (-> (ByteBuffer/allocate 8) (.order ByteOrder/LITTLE_ENDIAN)
      (.putInt (int len)) (.putInt (int tag)) .array))

(defn send! [{:keys [^DataOutputStream out]} tag ^String payload]
  (let [bytes (.getBytes payload "UTF-8")
        data  (byte-array (inc (count bytes)))]          ; + NUL terminator
    (System/arraycopy bytes 0 data 0 (count bytes))
    (.write out (header (count data) tag))
    (.write out data)
    (.flush out)))

(defn recv! [{:keys [^DataInputStream in]}]
  (let [hdr (byte-array 8)]
    (.readFully in hdr)
    (let [bb   (-> (ByteBuffer/wrap hdr) (.order ByteOrder/LITTLE_ENDIAN))
          len  (.getInt bb)
          tag  (.getInt bb)
          data (byte-array len)]
      (.readFully in data)
      {:tag tag :raw data})))

(defn fields
  "The game separates fields inside one payload with NUL bytes."
  [^bytes raw]
  (remove str/blank? (str/split (String. raw "UTF-8") #"\u0000")))

(defn recv-tag!
  "Read frames until one carries `tag`. Anything else was unsolicited; keep it for inspection."
  [c tag]
  (loop []
    (let [m (recv! c)]
      (if (= (:tag m) tag)
        m
        (do (swap! (:stray c) conj [(:tag m) (str/join " " (fields (:raw m)))]) (recur))))))

(defn states!
  "Ask for the Lua states. Returns {name index}. Indices shift as screens load, so ask every time."
  [c]
  (locking c
    (send! c TAG_HANDSHAKE "LSQ:")
    (into (sorted-map)
          (map (fn [[i n]] [n (Long/parseLong i)]))
          (partition 2 (fields (:raw (recv-tag! c TAG_HANDSHAKE)))))))

(defn handshake! [c]
  (locking c
    (send! c TAG_HANDSHAKE "APP:")
    {:app (fields (:raw (recv-tag! c TAG_HANDSHAKE))) :states (states! c)}))

(defn run!
  "Run `code` in the Lua state named `state`. Collects print() output until the game's ack.
   One request and its reply hold the connection, so threads sharing it never interleave frames."
  [c state code]
  (locking c
    (let [idx (or (get (states! c) state)
                  (let [port (.getPort ^Socket (:socket c)) known (keys (states! c))]
                    (throw (ex-info (str "no Lua state " state " on port " port
                                         (if known (str " (have: " (str/join ", " known) ")") " (the game lists no states there)"))
                                    {:state state :port port :states known}))))]
      (send! c TAG_COMMAND (str "CMD:" idx ":" code))
      (loop [out []]
        (let [{:keys [tag raw]} (recv! c)]
          (cond
            (= tag TAG_OUTPUT)                                ; "O\0<state>: <text>\0"
            (let [text (second (fields raw))
                  cut  (.indexOf ^String text ": ")]
              (if (= (subs text 0 (max cut 0)) state)         ; another state's print() lands here too
                (recur (conj out (subs text (+ 2 cut))))
                (do (swap! (:stray c) conj [tag text]) (recur out))))
            (= tag TAG_COMMAND)                               ; "\0" on success, "ERR:...\0" on failure
            (let [msg (String. raw 0 (max 0 (dec (count raw))) "UTF-8")]
              (if (str/starts-with? msg "ERR:") {:out out :error (subs msg 4)} {:out out}))
            :else (recur out)))))))
