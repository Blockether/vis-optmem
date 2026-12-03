(ns vis-optmem.store
  (:require [babashka.fs :as fs]
            [babashka.http-client :as http]
            [cheshire.core :as json]
            [clojure.string :as str]
            [vis.extension :as vis]
            [vis-optmem.file-store :as files]
            [vis-optmem.text :as text]))

(def personal "personal")
(def team "team")
(def all "all")

(defn check-scope [scope]
  (when-not (#{personal team} scope)
    (text/fail (str "scope=" (text/repr scope)
                    (if (= all scope) " works only with memo/recall. " " is not a memory. ")
                    "Use 'personal' or 'team'."))))

(defn- variable [scope suffix]
  (str (if (= team scope) "MEMORY_TEAM_" "MEMORY_") suffix))
(defn- env [scope suffix] (or (vis/getenv (variable scope suffix)) ""))
(defn- reference [scope] (text/trim (env scope "STORE")))
(defn language [scope] (env scope "LANGUAGE"))
(defn team-set? [] (boolean (or (seq (reference team)) (seq (env team "DIR")))))

(defn absolute-path [p]
  (let [p (fs/expand-home p)]
    (fs/normalize
     (if (fs/absolute? p)
       p
       (let [root (some-> (resolve 'vis.extension/workspace-root) (apply []))]
         (when-not (and (string? root) (fs/absolute? root))
           (text/fail "This Vis version cannot resolve a relative path. Give an absolute path or update Vis."))
         (fs/path root p))))))

(defn- folder [scope]
  (when-let [p (or (not-empty (env scope "DIR")) (when (= scope personal) "~/.optmem/memory"))]
    (absolute-path p)))

(defn- remote-config [scope]
  (let [name (variable scope "STORE_CONFIG"), raw (text/trim (env scope "STORE_CONFIG"))
        config (if (empty? raw) {} (try (json/parse-string-strict raw)
                                        (catch Exception _ (text/fail (str name " is not valid JSON.")))))]
    (when-not (map? config) (text/fail (str name " must be a JSON object.")))
    (let [{:strs [url memory token token_variable timeout_s]
           :or {memory team token_variable "MEMORY_STORE_TOKEN" timeout_s 30.0}} config]
      (when-not (and (string? url) (re-find #"(?i)^https?://" url) (string? memory)
                     (or (nil? token) (string? token)) (string? token_variable)
                     (number? timeout_s) (pos? timeout_s))
        (text/fail (str name " must give an HTTP URL and valid RemoteStore options.")))
      (when (seq (remove #{"url" "memory" "token" "token_variable" "timeout_s"} (keys config)))
        (text/fail (str name " contains an unknown RemoteStore option.")))
      (when (and (not (seq token)) (not= token_variable "MEMORY_STORE_TOKEN"))
        (text/fail "Babashka RemoteStore reads tokens from MEMORY_STORE_TOKEN. Use that variable or configure token."))
      (let [timeout-ms (max 1 (long (* timeout_s 1000)))]
        {:url url :memory memory :token (or (not-empty token) (vis/getenv token_variable))
         :token-variable token_variable :timeout-ms timeout-ms
         :client (http/client {:connect-timeout timeout-ms :follow-redirects :never})
         :location (str memory " at " url)}))))

(defn select-store [scope]
  (check-scope scope)
  (if-let [ref (not-empty (reference scope))]
    (if (= ref "vis_optmem.remote:RemoteStore")
      (assoc (remote-config scope) :kind :remote)
      (text/fail (str (variable scope "STORE") ": Custom stores need the Python runtime. "
                      "Use a memory folder or vis_optmem.remote:RemoteStore with Babashka.")))
    (if-let [path (folder scope)]
      (do (when (and (= scope team) (empty? (reference personal)) (= path (folder personal)))
            (text/fail (str "MEMORY_TEAM_DIR is the personal memory folder " (files/pretty path)
                            ". Give the team memory its own folder.")))
          {:kind :file :path path :location (files/pretty path)})
      (text/fail (str "No team memory is set, so use the personal memory. To set one, "
                      "set MEMORY_TEAM_DIR to a folder that every person reaches, or MEMORY_TEAM_STORE to a shared store.")))))

(defn- protocol-string [s]
  (str "\"" (str/escape s (fn [c]
                            (or ({\" "\\\"" \\ "\\\\" \backspace "\\b" \formfeed "\\f"
                                  \newline "\\n" \return "\\r" \tab "\\t"} c)
                                (when (< (int c) 32) (format "\\u%04x" (int c)))))) "\""))

(defn- protocol-json [x]
  ;; The same separators and UTF-8 strings as Python json.dumps(ensure_ascii=False).
  (cond (map? x) (str "{" (str/join ", " (map (fn [[k v]] (str (protocol-string k) ": " (protocol-json v))) x)) "}")
        (sequential? x) (str "[" (str/join ", " (map protocol-json x)) "]")
        (string? x) (protocol-string x)
        :else (json/generate-string x)))

(defn- remote-call [{:keys [url memory token token-variable timeout-ms client]} op args]
  (let [request {:headers (cond-> {"Content-Type" "application/json"} (seq token) (assoc "Authorization" (str "Bearer " token)))
                 :body (text/utf8 (protocol-json (array-map "version" 1 "memory" memory "op" op "args" args)))
                 :timeout timeout-ms
                 :client client
                 :throw false}
        {:keys [status body]} (try (http/post url request)
                                   (catch java.io.IOException e
                                     (text/fail (str "Cannot reach the memory service at " url ": " (ex-message e) "."))))
        result (try (json/parse-string-strict body) (catch Exception _ nil))]
    (if (<= 200 status 299)
      (if (and (map? result) (contains? result "result"))
        (result "result")
        (text/fail (str "The memory service at " url " returned no result.")))
      (let [{:strs [type message]} (get result "error")
            message (or message (str "HTTP " status))]
        (case type
          "PermissionError" (text/fail (str message " Check the token in $" token-variable "."))
          "ValueError" (throw (ex-info message {:kind type}))
          "LookupError" (text/fail message)
          (text/fail (str "The memory service at " url " failed: " message)))))))

(defn invoke [store op & [args]]
  (let [args (or args {})]
    (if (= :file (:kind store))
      (files/operation (:path store) op args)
      (try (remote-call store op args)
           (catch clojure.lang.ExceptionInfo e
             (if (and (= op "note") (= "ValueError" (:kind (ex-data e)))
                      (str/starts-with? (ex-message e) "Unknown op 'note'"))
               (let [{:strs [date text force]} args]
                 (if-let [twin (when-not force (remote-call store "duplicate" {"text" text}))]
                   [twin false]
                   [{"id" (remote-call store "append" {"items" [[date text]]}) "date" date "text" text} true]))
               (throw e)))))))

(defn current-sizes [store] (merge files/defaults (invoke store "overrides")))
(defn open-store [scope]
  (let [store (select-store scope)]
    (when-not (invoke store "exists") (invoke store "create"))
    (when (= :file (:kind store)) (files/prepare! (:path store)))
    [store (current-sizes store)]))

(defn entries [store lo hi] (invoke store "entries" {"lo" lo "hi" hi}))
(defn entry [store n] (first (entries store n (inc n))))
(defn summary [store lo hi] (invoke store "summary" {"lo" lo "hi" hi}))
(defn next-block [store total] (first (invoke store "due" {"total" total "limit" 1})))
(defn due-count [store total] (invoke store "due_count" {"total" total}))
