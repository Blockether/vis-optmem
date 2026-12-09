(ns vis-optmem.core-test
  (:require [babashka.fs :as fs]
            [cheshire.core :as json]
            [clojure.string :as str]
            [clojure.test :refer [deftest is run-tests testing]]
            [vis.extension :as vis]
            [vis-optmem.core :as memo]
            [vis-optmem.guard :as guard]
            [vis-optmem.search :as search]
            [vis-optmem.text :as text]))

(defn- host [workspace env]
  (fn [op arg]
    (case op :env (get env arg) :workspace-root (str workspace))))

(deftest tools-read-and-write-the-same-memory
  (fs/with-temp-dir [p {}]
    (binding [vis/*host-call* (host p {"MEMORY_DIR" "memory" "MEMORY_TEAM_DIR" "team"})]
      (is (:is-new (memo/init {})))
      (is (:is-awake (memo/wake {})))
      (let [source (fs/path p "old.txt")]
        (spit (fs/file source) "2000-01-01 First fact.\n")
        (is (= 0 (:last (memo/import-memories "old.txt" {})))))
      (is (= 1 (:id (memo/note "The deploy uses a blue server." {}))))
      (is (= "0-1" (-> (memo/nap {}) :request :block)))
      (is (= "0-1" (:saved (memo/nap {:block "0-1" :summary "Use the blue server."}))))
      (is (= 2 (count (:halves (memo/zoom "0-1" {})))))
      (is (= 1 (:total (memo/recall {:pattern "DEPLOY" :scope "all"}))))
      (is (= ["WAKE_LINES"] (:changed (memo/config {:changes {"WAKE_LINES" 1}}))))
      (is (= ["#0-1 Use the blue server."] (:lines (memo/wake {}))))
      (is (= ["0-1"] (:blocks (memo/forget "0-1" {}))))
      (is (= "0-1" (-> (memo/wake {}) :request :block))))))

(deftest prompt-reads-the-wake-reply-after-json
  (load-file "extension.bb")
  (fs/with-temp-dir [p {}]
    (binding [vis/*host-call* (host p {"MEMORY_DIR" "memory"})]
      (let [prompt ((ns-resolve 'vis-optmem.extension 'prompt) {})
            example (second (re-find #"wake personal memory with (.+?), unless" prompt))
            reply (json/parse-string (json/generate-string (memo/wake {})))]
        (binding [*ns* (the-ns 'vis-optmem.core-test)]
          (with-redefs [memo/wake (constantly reply)]
            (is (= (str (get reply "text") "\n") (with-out-str (eval (read-string example)))))))))))

(deftest tool-errors
  (fs/with-temp-dir [p {}]
    (let [memory (fs/path p "memory")]
      (binding [vis/*host-call* (host p {"MEMORY_DIR" "memory" "MEMORY_LANGUAGE" "en"})]
        (is (= (str memory) (:path (memo/init {}))))
        (is (false? (:is-new (memo/init {}))))
        (is (thrown-with-msg? Exception #"No team memory is set" (memo/init {:scope "team"})))
        (is (thrown-with-msg? Exception #"part starts at 1" (memo/wake {:part 0})))
        (is (thrown-with-msg? Exception #"memory is empty" (memo/note " " {})))
        (is (thrown-with-msg? Exception #"seems to be in Polish" (memo/note "To jest ważna informacja o tym, jak działa nasz system." {})))
        (is (thrown-with-msg? Exception #"Give both block and summary" (memo/nap {:block "0-1"})))
        (is (thrown-with-msg? Exception #"Bad regular expression" (memo/recall {:pattern "["})))
        (is (thrown-with-msg? Exception #"not a block" (memo/zoom "bad" {})))
        (is (thrown-with-msg? Exception #"No summary at #0-1" (memo/forget "0-1" {})))
        (is (thrown-with-msg? Exception #"is not a size" (memo/config {:changes {"BAD" 1}})))
        (is (thrown-with-msg? Exception #"positive whole number" (memo/config {:changes {"WAKE_LINES" false}})))
        (spit (fs/file p "bad.txt") "2025-01-01 First imported fact.\n2025-02-30 Invalid date.\n")
        (is (thrown-with-msg? Exception #"not a real date" (memo/import-memories "bad.txt" {})))
        (is (= 0 (:at (memo/wake {}))))
        (is (= 0 (:id (memo/note "Use the deploy script." {}))))
        (is (thrown-with-msg? Exception #"already says it" (memo/note "Use the deploy script." {})))
        (is (= 1 (:id (memo/note "Use the deploy script." {:force true})))))
      (binding [vis/*host-call* (host p {"MEMORY_STORE" "custom:factory"})]
        (is (thrown-with-msg? Exception #"Custom stores need the Python runtime" (memo/init {})))))))

(deftest shared-guard-rules
  (doseq [[i {:strs [text what language limit problem]}]
          (map-indexed vector (json/parse-string-strict (slurp "../tests/fixtures/guard.json")))]
    (testing (str "Guard case " i)
      (let [line (if (string? text) text (apply str text)),
            result (try (guard/problem (if limit (text/check-line line limit what) line) what language)
                        (catch Exception e (ex-message e)))]
        (if (re-find #"\p{Cs}" line)
          (is (str/includes? result "surrogate"))
          (is (= problem result)))))))

(deftest shared-duplicate-name-rules
  (doseq [{:strs [a b same]} (get (json/parse-string-strict (slurp "../tests/fixtures/names.json")) "same_names")]
    (is (= same (search/same-names? a b) (search/same-names? b a)))))

(defn -main [& _]
  (let [{:keys [fail error]} (run-tests 'vis-optmem.core-test)]
    (when (pos? (+ fail error)) (System/exit 1))))
