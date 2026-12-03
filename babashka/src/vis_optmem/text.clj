(ns vis-optmem.text
  (:require [clojure.string :as str])
  (:import [java.nio.charset StandardCharsets]
           [java.text Normalizer Normalizer$Form]
           [java.util Locale]))

(defn fail [message] (throw (ex-info message {})))
(defn lower [^String s] (.toLowerCase s Locale/ROOT))
(defn upper [^String s] (.toUpperCase s Locale/ROOT))
(defn trim [s] (str/replace s #"(?U)^[\s\x1c-\x1f]+|[\s\x1c-\x1f]+$" ""))
(defn rtrim [s] (str/replace s #"(?U)[\s\x1c-\x1f]+$" ""))
(defn utf8 [^String s]
  (when (re-find #"[\p{Cs}]" s)
    (fail "The text is not valid UTF-8. Replace the unpaired Unicode surrogate."))
  (.getBytes s StandardCharsets/UTF_8))
(defn bytes-count [s] (alength (utf8 s)))
(defn decode [data]
  (str (.decode (.newDecoder StandardCharsets/UTF_8) (java.nio.ByteBuffer/wrap data))))
(defn plural [n one many] (str n " " (if (= n 1) one many)))
(defn block-name [lo hi] (str lo "-" (dec hi)))
(defn prefix [^String s n]
  (subs s 0 (.offsetByCodePoints s 0 (min n (.codePointCount s 0 (count s))))))

(defn repr [s]
  ;; Match the Python display of a quoted string, without exposing extra data.
  (let [q (if (and (str/includes? s "'") (not (str/includes? s "\""))) "\"" "'")]
    (str q (str/escape s {\newline "\\n" \return "\\r" \tab "\\t" \\ "\\\\" (first q) (str "\\" q)}) q)))

(defn parse-block [block]
  (if-let [[_ a b] (re-matches #"#?([0-9]+)-([0-9]+)" (trim (str block)))]
    (let [lo (parse-long a), end (parse-long b), hi (if (and end (< end Long/MAX_VALUE)) (inc end) 0)
          size (if lo (- hi lo) 0)]
      (when-not (and (<= 2 size) (zero? (bit-and size (dec size))) (zero? (mod lo size)))
        (fail (str block " is not a block. A block holds 2, 4, 8 ... memories and starts at a multiple of its size, like 16-31.")))
      [lo hi])
    (fail (str (repr (str block)) " is not a block. Copy one from the memory, like 16-31."))))

(defn damaged [lo hi]
  (fail (str "The summary of #" (block-name lo hi) " is damaged. Call (memo/forget "
             (pr-str (block-name lo hi)) " {}), then (memo/nap {}) to write it again.")))

(defn- checked-line [text limit what trim-extra?]
  (when-not (string? text) (fail (str "The " what " must be a string.")))
  (let [line (trim text), size (bytes-count line)]
    (cond
      (empty? line) (fail (str "The " what " is empty. Write one line of text."))
      (re-find #"[\n\r]" line)
      (fail (str "The " what " has " (count (str/split line #"\r\n|[\n\r\x0b\x0c\x1c-\x1e\x85\u2028\u2029]"))
                 " lines. Write one line: merge them, or save them one by one."))
      (<= size limit) [line 0]
      (and trim-extra? (<= size (+ limit 2)))
      (let [short (-> line (str/replace #"(?U)\s+" " ") (str/replace #" ([,.;:!?])" "$1"))
            short (if (and (> (bytes-count short) limit) (str/ends-with? short ".")) (subs short 0 (dec (count short))) short)
            short (loop [s short]
                    (if (> (bytes-count s) limit)
                      (recur (subs s 0 (.offsetByCodePoints ^String s (count s) -1)))
                      (rtrim s)))]
        (when (empty? short) (fail (str "The " what " is empty. Write one line of text.")))
        [short (- size (bytes-count short))])
      :else (fail (str "The " what " is too long: " size " bytes, and the limit is " limit
                       ". Letters with accents use 2 bytes. Make it shorter.")))))

(defn check-line [s limit what] (first (checked-line s limit what false)))
(defn fit-line [s limit what] (checked-line s limit what true))

(defn visible [s]
  (str/replace (Normalizer/normalize s Normalizer$Form/NFKC) #"\p{Cf}" ""))
