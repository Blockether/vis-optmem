(ns vis-optmem.guard
  (:require [clojure.string :as str]
            [vis-optmem.text :as text]))

;; Keep these rules in sync with guard.py and cloudflare/src/guard.js.
;; The shared guard fixture runs against all three implementations.
(defn- regex [pattern] (re-pattern (str "(?U)" pattern)))

(def ^:private secrets
  [["a private key" (regex "-----BEGIN[A-Z ]*PRIVATE KEY")]
   ["a JSON Web Token" (regex "\\beyJ[\\w-]{8,}\\.eyJ[\\w-]{8,}\\.[\\w-]{8,}")]
   ["an AWS access key" (regex "\\b(?:AKIA|ASIA|ABIA|ACCA)[A-Z0-9]{16}\\b")]
   ["a GitHub token" (regex "\\b(?:gh[pousr]_[A-Za-z0-9]{36,}|github_pat_\\w{22,})")]
   ["a GitLab token" (regex "\\bgl(?:pat|dt|ptt|rt|cbt|soat)-[\\w-]{20,}")]
   ["a Slack token" (regex "\\bxox[abposre]-[A-Za-z0-9-]{10,}|hooks\\.slack\\.com/(?:services|workflows)/[\\w/-]{20,}")]
   ["a Google API key" (regex "\\bAIza[\\w-]{35}")]
   ["a Google OAuth secret" (regex "\\bya29\\.[\\w-]{20,}|\\bGOCSPX-[\\w-]{20,}")]
   ["an Anthropic key" (regex "\\bsk-ant-[a-z]+\\d*-[\\w-]{20,}")]
   ["an OpenAI key" (regex "\\bsk-(?:proj-|svcacct-|admin-)?[\\w-]*?[A-Za-z0-9]{20,}")]
   ["a Stripe key" (regex "\\b[rs]k_(?:live|test)_[A-Za-z0-9]{16,}")]
   ["an npm token" (regex "\\bnpm_[A-Za-z0-9]{36}\\b")]
   ["a Hugging Face token" (regex "\\bhf_[A-Za-z]{34}\\b")]])
(def ^:private bearer (regex "(?i)\\b(bearer|basic)\\s+([\\w.~+/=-]+)"))
(def ^:private url-password (regex "\\b[a-z][a-z0-9+.-]*://[^\\s/:@]+:([^\\s/@]+)@"))
(def ^:private url-user (regex "\\b[a-z][a-z0-9+.-]*://([^\\s/:@]{20,})@"))
(def ^:private assigned (regex "(?i)\\b[\\w.-]*?(?:password|passwd|pwd|passphrase|secret|token|api[_-]?key|access[_-]?key|private[_-]?key|credentials?)[\\\"']?\\s*(?::|=>?)\\s*[\\\"']?([^\\s\\\"'`,;]+)"))
(def ^:private profanity (regex "(?i)\\w*fuck\\w*|\\bf[*#@]+ck\\w*|\\b(?:bull|dip|horse)?shit\\w*|\\bsh[*#@!]+t\\b|\\bcunts?\\b|\\bbitch\\w*|\\bassholes?\\b|\\bdickheads?\\b|\\bwank(?:er|ers|ing)\\b|\\btwats?\\b|\\bbastards?\\b|\\w*(?:kurw|pierdol|pierdal|jeba[cćlnł]|jebi|jebn|zjeb|pizd)\\w*|\\b(?:ch|h)uj(?!i)\\w*|\\bkutas\\w*|\\bcip(?:a|e|y|ą|ę|ie)\\b|\\bdziwk\\w*"))

(def ^:private placeholders #{"apikey" "changeme" "empty" "example" "hidden" "key" "none" "null" "pass" "passwd" "password" "redacted" "secret" "token" "xxx"})

(def ^:private languages
  [["en" "English" #{"about" "after" "also" "an" "and" "are" "as" "at" "be" "been" "before" "but" "by" "can" "could" "did" "do" "does" "each" "for" "from" "had" "has" "have" "he" "how" "if" "in" "into" "is" "it" "its" "just" "more" "most" "must" "not" "of" "on" "only" "or" "other" "she" "should" "some" "such" "than" "that" "the" "their" "then" "there" "these" "they" "this" "those" "to" "was" "we" "were" "what" "when" "where" "which" "who" "will" "with" "would" "you"} ""]
   ["pl" "Polish" #{"albo" "ale" "bez" "bo" "być" "był" "była" "było" "będzie" "czy" "dla" "do" "gdy" "ich" "jak" "jako" "jego" "jej" "jest" "jeśli" "już" "która" "które" "który" "lub" "ma" "mają" "między" "może" "można" "na" "nad" "nie" "od" "oraz" "po" "pod" "przed" "przez" "przy" "się" "są" "ta" "tak" "te" "tego" "tej" "ten" "też" "trzeba" "tylko" "tym" "w" "więc" "z" "ze" "że"} "ąćęłńśźż"]
   ["de" "German" #{"aber" "als" "auch" "auf" "aus" "bei" "das" "dass" "dem" "den" "der" "des" "die" "ein" "eine" "einen" "für" "haben" "hat" "ist" "kann" "mit" "nach" "nicht" "noch" "nur" "oder" "sich" "sind" "und" "von" "wenn" "werden" "wie" "wird" "zu"} "äöüß"]
   ["fr" "French" #{"au" "aux" "avec" "avoir" "ce" "cette" "dans" "des" "du" "est" "fait" "la" "le" "les" "mais" "ne" "ou" "par" "pas" "plus" "pour" "que" "qui" "sans" "sont" "sur" "une" "être"} "çèêàùâîôûë"]
   ["es" "Spanish" #{"como" "con" "del" "el" "es" "esta" "este" "hay" "las" "los" "muy" "más" "para" "pero" "por" "que" "ser" "sin" "sobre" "son" "también" "una"} "ñ¿¡"]
   ["it" "Italian" #{"alla" "anche" "che" "come" "con" "dei" "della" "delle" "gli" "il" "nel" "non" "più" "questa" "questo" "sono" "una"} ""]
   ["pt" "Portuguese" #{"com" "como" "das" "dos" "esta" "este" "mais" "mas" "não" "os" "para" "pela" "pelo" "que" "são" "também" "uma"} "ãõ"]
   ["nl" "Dutch" #{"als" "bij" "dat" "een" "en" "het" "maar" "met" "naar" "niet" "ook" "op" "van" "voor" "wordt" "zijn"} "ĳ"]])

(defn- entropy [s]
  (let [n (.codePointCount ^String s 0 (count s))]
    (- (reduce + (for [cnt (vals (frequencies (.toArray (.codePoints ^String s))))
                       :let [p (/ (double cnt) n)]]
                   (* p (/ (Math/log p) (Math/log 2))))))))

(defn- random-value? [s]
  (let [s (str/replace s #"^\.+|\.+$" "")]
    (and (>= (.codePointCount ^String s 0 (count s)) 8)
         (not (placeholders (text/lower s)))
         (not (re-find #"[$<>{}()\[\]%]" s))
         (not (re-matches #"[*x.]+" s))
         (let [classes (count (filter #(re-find % s)
                                      [#"[a-z]" #"[A-Z]" #"[0-9]" #"(?U)[^\w]|_"]))]
           (or (>= classes 3) (and (>= classes 2) (>= (entropy s) 3.0)))))))

(defn- secret-kind [s]
  (or (some (fn [[kind p]] (when (re-find p s) kind)) secrets)
      (when (some (fn [[_ v]] (and (not (placeholders (text/lower v)))
                                   (not (re-find #"[$<>{}%*]" v))))
                  (re-seq url-password s))
        "a password in a URL")
      (when (some (fn [[_ v]] (and (random-value? v) (>= (entropy v) 3.8))) (re-seq url-user s))
        "a token in a URL")
      (some (fn [[_ kind v]] (when (random-value? v) (str "a " (str/capitalize kind) " authorization value")))
            (re-seq bearer s))
      (when (some (comp random-value? second) (re-seq assigned s)) "a password or token value")))

(defn- language-problem [s what raw]
  (let [code (text/lower (text/trim raw)), codes (mapv first languages)]
    (when (seq code)
      (when-not (some #{code} codes)
        (text/fail (str "Unknown memory language " (text/repr raw) ". Use one of: " (str/join ", " codes) ".")))
      (let [words (->> (str/split s #"(?U)\s+")
                       (map #(str/replace % #"^[.,;:!?()\[\]{}\"'`]+|[.,;:!?()\[\]{}\"'`]+$" ""))
                       (filter #(and (re-matches #"\p{L}+" %) (= (text/lower %) %) (not= (text/upper %) %))))]
        (when (>= (count words) 4)
          (let [scores (for [[id label common letters] languages]
                         [id label (count (filter (fn [w] (or (common w) (some (set letters) w))) words))])
                [_ wanted score] (some #(when (= code (first %)) %) scores)
                [_ other n] (first (sort-by (comp - #(nth % 2)) (remove #(= code (first %)) scores)))]
            (when (and (> n score) (or (>= n 2) (zero? score)))
              (str "Not " (if (= what "search text") "searched" "saved") ": the " what " seems to be in " other
                   ", and this memory keeps " wanted " only. Write it again in " wanted "."))))))))

(defn problem [s what language]
  (let [s (text/visible s)]
    (or (language-problem s what language)
        (when-not (= what "search text")
          (if-let [kind (secret-kind s)]
            (str "Not saved: the " what " seems to hold " kind ". Memories never change, so a "
                 "secret would stay there for ever. Save the fact without the value, like "
                 "\"the deploy token is in the DEPLOY_TOKEN variable\".")
            (when (re-find profanity s)
              (str "Not saved: the " what " has profanity. Write it again in professional language.")))))))

(defn check! [s what language]
  (when-let [reason (problem s what language)] (text/fail reason)))
