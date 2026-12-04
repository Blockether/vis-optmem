(ns vis-optmem.extension
  (:require [vis-optmem.core :as core]))

(defn- init
  [opts]
  (core/init opts))

(defn- wake
  [opts]
  (core/wake opts))

(defn- note
  [memory opts]
  (core/note memory opts))

(defn- nap
  [opts]
  (core/nap opts))

(defn- recall
  [opts]
  (core/recall opts))

(defn- zoom
  [block opts]
  (core/zoom block opts))

(defn- forget
  [block opts]
  (core/forget block opts))

(defn- config
  [opts]
  (core/config opts))

(defn- import-memories
  [path opts]
  (core/import-memories path opts))
