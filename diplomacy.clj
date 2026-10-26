(ns diplomacy
  "Part 3: who the human has met, which leader is talking, and how to answer."
  (:require [orders :refer [lua! P]] [clojure.string :as str]))

(def view "/InGame/DiplomacyActionView")

(def session-lua
  "Prints one SESSION line per open session with the local player, then what the
   leader screen is showing: the leader's line, the reason line, and the choice
   buttons in the conversation stack."
  (str P "local me = p:GetID()
   for i = 0, 63 do
     local o = Players[i]
     if o and i ~= me and o:IsAlive() and o:IsMajor() then
       local sid = DiplomacyManager.FindOpenSessionID(me, i)
       if sid and sid >= 0 then
         local info = DiplomacyManager.GetSessionInfo(sid)
         local cfg = PlayerConfigurations[i]
         print('SESSION', sid, i, Locale.Lookup(cfg:GetLeaderName()), Locale.Lookup(cfg:GetCivilizationShortDescription()), 'opened by', info and info.FromPlayer == me and 'us' or 'them')
       end
     end
   end
   local v = ContextPtr:LookUpControl('" view "')
   if v and not v:IsHidden() then
     local t = ContextPtr:LookUpControl('" view "/LeaderResponseText')
     local r = ContextPtr:LookUpControl('" view "/LeaderReasonText')
     if t then print('SAYS', t:GetText()) end
     if r and r:GetText() and r:GetText() ~= '' then print('REASON', r:GetText()) end
     local stack = ContextPtr:LookUpControl('" view "/ConversationSelectionStack')
     if stack then
       for _, b in ipairs(stack:GetChildren()) do
         if not b:IsHidden() then
           for _, l in ipairs(b:GetChildren()) do
             local ok, text = pcall(function() return l:GetText() end)
             if ok and text and text ~= '' then print('CHOICE', text) end
           end
         end
       end
     end
   end"))

(defn sessions [c] (lua! c "InGame" session-lua))

(def tools
  [{:name "diplomacy"
    :description "Every major civilization the human has met (id, leader, civ, war or peace, diplomatic state), then any open diplomacy session and what the leader on screen is saying, with the choices offered. A session that is open holds the engine, so answer it before end_turn."
    :inputSchema {:type "object" :properties {}}
    :run (fn [c _]
           (str/join "\n"
             (concat
               (lua! c "InGame" (str P "local me = p:GetID() local d = p:GetDiplomacy() for i = 0, 63 do local o = Players[i] if o and i ~= me and o:IsAlive() and o:IsMajor() and d:HasMet(i) then local cfg = PlayerConfigurations[i] local state = p:GetDiplomaticAI():GetDiplomaticStateIndex(i) local name = GameInfo.DiplomaticStates[state] and GameInfo.DiplomaticStates[state].StateType or state print(i, Locale.Lookup(cfg:GetLeaderName()), Locale.Lookup(cfg:GetCivilizationShortDescription()), d:IsAtWarWith(i) and 'WAR' or 'PEACE', name) end end"))
               (let [s (sessions c)] (if (seq s) s ["no open session"])))))}
   {:name "diplomacy_respond"
    :description "Answer the leader on screen. response is POSITIVE (the friendly choice), NEGATIVE (decline), or EXIT (close the session). Returns what the screen shows afterwards; call again while the leader is still talking. When the only choice left is Goodbye, EXIT is the answer."
    :inputSchema {:type "object"
                  :properties {:player_id {:type "integer" :description "the other leader's player id, from diplomacy"}
                               :response {:type "string" :enum ["POSITIVE" "NEGATIVE" "EXIT"]}}
                  :required ["player_id" "response"]}
    :run (fn [c {:keys [player_id response]}]
           (lua! c "InGame" (str P "local sid = DiplomacyManager.FindOpenSessionID(p:GetID(), " player_id ") if not sid or sid < 0 then error('no open session with player " player_id "') end "
                                   (if (= response "EXIT")
                                     "DiplomacyManager.CloseSession(sid) print('closed session ' .. sid)"
                                     (str "DiplomacyManager.AddResponse(sid, p:GetID(), '" response "') print('" response " sent on session ' .. sid)"))))
           (Thread/sleep 1000)
           (let [after (sessions c)]
             (str/join "\n" (if (seq after) after ["session closed; the leader screen is down"]))))}])
