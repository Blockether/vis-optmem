(ns vis-optmem.search
  (:require [clojure.set :as set]
            [clojure.string :as str]
            [vis-optmem.text :as text])
  (:import [java.text Normalizer Normalizer$Form]
           [java.util.regex Pattern PatternSyntaxException]))

(defn entry-line [{:strs [id date text]}] (str "#" id " " date " " text))

;; Python's named group and back-reference spellings differ from Java's.
(defn regex [pattern]
  (try
    (->> (-> pattern
             (str/replace #"\(\?P<([A-Za-z][A-Za-z0-9]*)>" "(?<$1>")
             (str/replace #"\(\?P=([A-Za-z][A-Za-z0-9]*)\)" "\\\\k<$1>")
             (str/replace "\\Z" "\\z"))
         (#(Pattern/compile % (bit-or Pattern/CASE_INSENSITIVE Pattern/UNICODE_CASE Pattern/UNICODE_CHARACTER_CLASS))))
    (catch PatternSyntaxException e
      (text/fail (str "Bad regular expression: " (.getDescription e) ". To search plain words, give them as :about \"...\".")))))

(def ^:private envs (set (str/split "dev development staging stage prod production preprod qa uat sandbox" #" ")))
(defn- proper-stem [token]
  (str "name:" (text/prefix (str/replace (Normalizer/normalize (text/lower token) Normalizer$Form/NFKD)
                                         #"\p{M}" "") 5)))
(defn- tokens [s]
  (loop [raws (seq (str/split (text/trim s) #"(?U)\s+")), start? true, out []]
    (if-let [raw (first raws)]
      (let [token (str/replace raw #"^[(\"'`\[{]+|[.,;:!?)\"'`\]}]+$" "")]
        (recur (next raws) (boolean (re-find #"[.!?][\"')\]]*$" raw))
               (cond-> out (seq token) (conj [token start?]))))
      out)))

(defn- names [toks]
  (into #{} (keep (fn [[t start?]]
                    (let [l (text/lower t)]
                      (cond (envs l) (str "env:" l)
                            (re-find #"[\p{N}\\/_.:@=$~#]|^-|\p{Ll}\p{Lu}|^\p{Lu}{2,}$" t) l
                            (and (not start?) (re-matches #"\p{Lu}\p{Ll}+" t)) (proper-stem t))))) toks))

(defn same-names? [a b]
  (let [ta (tokens a), tb (tokens b), na (names ta), nb (names tb)
        proper? #(str/starts-with? % "name:")
        proper (filter proper? (set/union na nb))]
    (and (= (set (remove proper? na)) (set (remove proper? nb)))
         (every? (set (map (comp proper-stem first) ta)) proper)
         (every? (set (map (comp proper-stem first) tb)) proper))))

(defn- words [s] (re-seq #"[\p{L}\p{N}_]+" (text/lower s)))
(defn- stems [s]
  (into #{} (comp (filter #(>= (.codePointCount ^String % 0 (count %)) 3)) (map #(text/prefix % 6))) (words s)))
(defn- duplicate-words [s]
  (into #{} (map #(if (re-find #"[\p{Nd}\p{No}]" %) % (text/prefix % 6))) (words s)))

(defn related [entries query limit]
  (let [wanted (stems query)]
    (if (or (empty? wanted) (< limit 1))
      []
      (let [[n counts found]
            (reduce (fn [[n counts found] entry]
                      (let [shared (set/intersection wanted (stems (entry "text")))]
                        [(inc n) (reduce #(update %1 %2 (fnil inc 0)) counts shared)
                         (cond-> found (seq shared) (conj [entry shared]))]))
                    [0 {} []] entries)
            weights (update-vals counts #(Math/log (+ 1 (/ (double n) %))))]
        (->> found (sort-by (fn [[entry shared]] [(- (reduce + (map weights (sort shared)))) (- (entry "id"))]))
             (take limit) (mapv first))))))

(defn duplicate [entries s]
  (let [words (duplicate-words s)]
    (some (fn [entry]
            (let [other (entry "text"), w (duplicate-words other)]
              (when (and (same-names? s other)
                         (>= (/ (count (set/intersection words w)) (double (count (set/union words w)))) 0.6))
                entry)))
          (related entries s 5))))

(defn matches [entries pattern newest]
  (let [p (regex pattern)]
    (reduce (fn [[n queue :as acc] e]
              (if (re-find p (entry-line e))
                [(inc n) (if (pos? newest)
                           (conj (if (= newest (count queue)) (pop queue) queue) e)
                           queue)]
                acc))
            [0 clojure.lang.PersistentQueue/EMPTY] entries)))
