import {Prefs} from "./Prefs";
import {ContentTypeGroup, RandomSort, Resolution, SessionInfo, Sort, SortDirection, RegularSort, ThresholdFilter} from "./Model";
import {useLocation, useNavigate} from "react-router-dom";
import {buildUrl, copyParams} from "./Util";
import React from "react";

const resolutions: Array<Resolution> =
   [{ value: 0,    label: "Any", qualityLabel: "SD"},
    { value: 720,  label: "HD" },
    { value: 1080, label: "FHD"},
    { value: 2160, label: "4K"}]

const sortingOptions: Array<{value: RegularSort, label: string}> = [
  { value: { field: "date_added", direction: "desc" }, label: "Date" },
  { value: { field: "title", direction: "asc" },       label: "Title" },
  { value: { field: "duration", direction: "asc" },    label: "Duration" }];

const defaultSortParam = "date_added;desc"

export const generateRandomSort = (): RandomSort => ({
  field: "random",
  seed: Math.floor(Math.random() * 65536).toString(),
  asOf: Date.now(),
})

const parseAsOf = (value: string | null | undefined): number | undefined => {
  if (!value || !/^\d{1,15}$/.test(value))
    return undefined

  const asOf = parseInt(value, 10)
  return asOf > 0 ? asOf : undefined
}

export const parseSortParam = (param: string, asOf?: string | null): Sort => {

  if (param.startsWith("random-")) {
    const seed = param.substring(7)
    if (/^\d{1,5}$/.test(seed) && parseInt(seed, 10) <= 65535) {
      return { field: "random", seed, asOf: parseAsOf(asOf) }
    }
  }

  const split = param.split(";")
  const field = split[0] as 'title' | 'date_added' | 'duration' | 'size'
  const dir   = split[1] as SortDirection
  return { field : field, direction: dir }
}

const sortAsParameter = (sort: Sort): string =>
  sort.field === "random" ? `random-${sort.seed}` : `${sort.field};${sort.direction}`

export const useSortParam = (): [Sort, (v: Sort) => void] => {
  const location = useLocation()
  const navigate = useNavigate()
  const urlParams = new URLSearchParams(location.search)
  const sort: Sort = parseSortParam(urlParams.get("s") || defaultSortParam, urlParams.get("as_of"))

  const updateParam = (s: Sort) => {
    const newParams = copyParams(urlParams)
    const sortParam = sortAsParameter(s)

    if (sortParam === defaultSortParam)
      newParams.delete("s")
    else
      newParams.set("s", sortParam)

    if (s.field === "random" && s.asOf !== undefined)
      newParams.set("as_of", s.asOf.toString())
    else
      newParams.delete("as_of")

    navigate(buildUrl(location.pathname, newParams))
  }

  return [sort, updateParam];
}

export const parseDurationParam = (s: string): [number?, number?] => {

  if (s === "-") 
    return [undefined, undefined]
  if (s.endsWith("-"))
    return [parseInt(s.substring(0, s.length-1)), undefined]
  else if (s.startsWith("-"))
    return [undefined, parseInt(s.substring(1))]
  else {
    const parts = s.split("-", 2)
    return [parseInt(parts[0]), parseInt(parts[1])]
  }
}

export const rangeAsParameter = (v: [number?, number?]) => {
  return `${v[0] !== undefined ? v[0] : ""}-${v[1] !== undefined ? v[1] : ""}`;
}

export const parseResolutionParam = (param: string): ThresholdFilter | undefined => {
  const [value, direction] = param.split("-", 2)
  const resolved = parseInt(value, 10)

  if (!resolved)
    return undefined

  return { value: resolved, direction: direction === "max" ? "max" : "min" }
}

export const resolutionAsParameter = (filter: ThresholdFilter | undefined) =>
  filter ? `${filter.value}-${filter.direction}` : "0"

export const parseThresholdRangeParam = (param: string): ThresholdFilter | undefined => {
  const [min, max] = parseDurationParam(param)

  if (min !== undefined)
    return { value: min, direction: "min" }
  if (max !== undefined)
    return { value: max, direction: "max" }

  return undefined
}

export const thresholdRangeAsParameter = (filter: ThresholdFilter | undefined) =>
  rangeAsParameter(filter
    ? [filter.direction === "min" ? filter.value : undefined, filter.direction === "max" ? filter.value : undefined]
    : [undefined, undefined])

const durationOptions: Array<{value: number, label: string}> = [
  { value: 0,    label: "Any" },
  { value: 60,   label: "1 minute" },
  { value: 600,  label: "10 minutes" },
  { value: 1800, label: "30 minutes" },
  { value: 3600, label: "60 minutes" }];

const uploadOptions: Array<{value: number, label: string}> = [
  { value: 0,         label: "Any" },
  { value: 3600,      label: "1 hour" },
  { value: 24 * 3600, label: "24 hours" },
  { value: 7 * 24 * 3600,  label: "7 days" },
  { value: 30 * 24 * 3600, label: "30 days" },
  { value: 365 * 24 * 3600, label: "1 year" }];

const contentTypeOptions: Array<{value: ContentTypeGroup, label: string}> = [
  { value: "image", label: "Images" },
  { value: "video", label: "Videos" },
  { value: "other", label: "Other" }];

export const parseContentTypeParam = (param: string): ContentTypeGroup[] =>
  param.split(",").filter((value): value is ContentTypeGroup => contentTypeOptions.some(option => option.value === value))

const defaultPrefs: Prefs = {
  showSidebar: false,
  theme:       "system",
  grid: {
    cellWidth:      320,
    aspectRatio:    "golden",
    orientation:    "landscape",
    showTitles:     true,
    showDuration:   true,
    showDates:      true,
    showResolution: true,
  },
  listView: {
    defaultAction: "view",
    showHoverPreview: false,
  },
}

const anonymousSession: SessionInfo = {
  userId: "anonymous",
  roles: [],
  isLoggedIn: () => false,
  isAdmin: () => false,
}

export const SessionContext = React.createContext<SessionInfo>(anonymousSession);

export const Constants = {

  anonymousSession: anonymousSession,

  imgAlt: "<image here>",

  preferenceKey: "prefs-v1",

  durationOptions: durationOptions,

  uploadOptions: uploadOptions,

  contentTypeOptions: contentTypeOptions,

  resolutions: resolutions,

  sortOptions: sortingOptions,

  defaultPreferences: defaultPrefs,

  minGridCellWidth: 96,

  maxGridCellWidth: 768,

  sideBarWidth: 150,
}

