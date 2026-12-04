(ns vis-optmem.bridge
  "Run tools against a test host, for the Python parity tests."
  (:require [cheshire.core :as json]
            [clojure.string :as str]
            [vis.extension :as vis]
            [vis-optmem.file-store :as files]))

(defn- wire [data]
  (cond (map? data) (into {} (map (fn [[k v]] [(str/replace (name k) "-" "_") (wire v)])) data)
        (sequential? data) (mapv wire data)
        :else data))

(defn- declared-tools []
  (let [contract (json/parse-string (slurp "../vis-extension.json" :encoding "UTF-8") true)
        [entry ns-name] (str/split (get-in contract [:implementations :babashka]) #"#" 2)]
    (load-file (str "../" entry))
    (into {}
          (for [{:keys [namespace methods]} (:groups contract)
                 {:keys [id]} methods
                :let [id (str/replace id "_" "-")
                      handler-var (ns-resolve (symbol ns-name) (symbol (str namespace "--" id)))]]
            [(keyword id) handler-var]))))

(defn -main [& [command path]]
  (if (= "hold-lock" command)
    (do (println "start") (flush)
        (files/locked path (fn [] (println "locked") (flush) (read-line))))
    (let [{:strs [workspace environment calls]} (json/parse-string-strict (slurp *in*)),
          vars (declared-tools)]
      (binding [vis/*host-call* (fn [op arg]
                                  (case op :workspace-root workspace :env (get environment arg)))]
        (println (json/generate-string
                  (mapv (fn [{:strs [tool args options]}]
                          (try
                            (let [f (get vars (keyword (str/replace tool "_" "-")))
                                  opts (update-keys (or options {}) #(keyword (str/replace % "_" "-")))]
                              {"result" (wire (apply f (conj (vec args) opts)))})
                            (catch Exception e {"error" (ex-message e)}))) calls)))))))
