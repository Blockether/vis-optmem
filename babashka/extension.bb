(ns vis-optmem.extension
  (:require [vis-optmem.core :as core]
            [vis-optmem.store :as store]))

(defn- memo--init
  [opts]
  (core/init opts))

(defn- memo--wake
  [opts]
  (core/wake opts))

(defn- memo--note
  [memory opts]
  (core/note memory opts))

(defn- memo--nap
  [opts]
  (core/nap opts))

(defn- memo--recall
  [opts]
  (core/recall opts))

(defn- memo--zoom
  [block opts]
  (core/zoom block opts))

(defn- memo--forget
  [block opts]
  (core/forget block opts))

(defn- memo--config
  [opts]
  (core/config opts))

(defn- memo--import-memories
  [path opts]
  (core/import-memories path opts))

(defn- status [scope]
  (try
    (if (and (= scope store/team) (not (store/team-set?)))
      {:store "unset"}
      (let [memory (store/select-store scope)]
        (if (store/invoke memory "exists")
          (let [total (store/invoke memory "count")]
            {:memories total :summaries_due (store/due-count memory total)
             :max_bytes (get (store/current-sizes memory) "ENTRY_CHARS")})
          {:store "missing" :path (:location memory)})))
    (catch Exception e {:store "unavailable" :error (ex-message e)})))

(defn- context [_env]
  {:memo {:personal (status store/personal) :team (status store/team)}})

(defn- prompt [_env]
  (let [limit (get (status store/personal) :max_bytes 340)]
    (str "Memo decisions. Never edit memory files. Read each result with (get result \"text\") and follow it.\n"
         "Before work, wake personal memory with (println (get (memo/wake {}) \"text\")), unless this is a subagent. "
         "Never wake team memory. Search before decisions. Write one fact in English per line, "
         "at most " limit " bytes. Save no secrets. Complete summaries when requested."
         (if (store/team-set?)
           " Save only general knowledge to team memory."
           " No team memory is set. Use personal memory only."))))
