import { CSSProperties } from "react";
import {Constants, rangeAsParameter} from "./Constants";
import {GridAspectRatio, GridOrientation} from "./Prefs";
import {ResourceSelection, SessionInfo} from "./Model";
import {FindResourcesParams} from "./generated";

export function buildUrl(path: string, urlParams: Map<string, string> | undefined) {

  let paramPath = ""

  if (urlParams)
    urlParams.forEach((val, key) => { paramPath += `&${key}=${val}` })

  const result = paramPath ? `${path}?${paramPath.substring(1)}` : path

  return result
}

export const titleFromPath = (path: string) => {
  const fileNameIncludingExtension = path.split('/').pop() || "Untitled"
  return fileNameIncludingExtension.split('.').slice(0, -1).join('.')
}

export function copyParams(params: URLSearchParams) {

  const copy = new Map<string, string>()
  params.forEach((val, key) => {
    copy.set(key, val)
  })

  return copy
}

let randomSession: { seed?: string, asOf: number } = { asOf: Date.now() }

/** Starts a new in-memory random-sort window. Called when the user picks a new random order. */
export const beginRandomSession = (seed: string): void => {
  randomSession = { seed, asOf: Date.now() }
}

const asOfForSeed = (seed: string): number => {
  if (randomSession.seed !== seed)
    beginRandomSession(seed)
  return randomSession.asOf
}

// https://stackoverflow.com/questions/15900485/
export function formatByteSize(bytes: number, decimals: number = 2) {
  if (bytes === 0) return '0 Bytes';

  const k = 1024;
  const dm = decimals < 0 ? 0 : decimals;
  const sizes = ['Bytes', 'KB', 'MB', 'GB', 'TB', 'PB', 'EB', 'ZB', 'YB'];

  const i = Math.floor(Math.log(bytes) / Math.log(k));

  return parseFloat((bytes / Math.pow(k, i)).toFixed(dm)) + ' ' + sizes[i];
}

const wellKnownUserLabels: Record<string, string> = {
  "00000000-0000-8000-8000-000000000000": "system",
  "00000000-0000-8000-8000-000000000001": "superuser",
}

/** Human-readable label for well-known system user ids; other ids are shown as-is. */
export function formatUserId(userId: string) {
  return wellKnownUserLabels[userId] ?? userId
}

export function labelForResolution(height: number) {
  const matches = Constants.resolutions.filter((e) => height >= e.value)
  const match = matches[matches.length-1]

  return match.qualityLabel ?? match.label
}

export function durationInMillisToString(duration: number) {

  const secondsInMillis = 1000;
  const minutesInMilis = 1000 * 60;
  const hoursInMillis = minutesInMilis * 60;

  const hours = Math.trunc(duration / hoursInMillis)
  const minutes = Math.trunc(duration % hoursInMillis / minutesInMilis)
  const seconds = Math.trunc(duration % minutesInMilis / secondsInMillis)

  let durationStr = ""

  if (hours > 0) {
    durationStr += `${hours}:`
    if (minutes < 10)
      durationStr += '0'
  }

  durationStr += `${minutes}:`

  if (seconds < 10)
    durationStr += '0'

  durationStr += `${seconds}`

  return durationStr
}

export function dateMillisToString(millis: number) {

  const date = new Date(millis)
  const days = zeroPad(date.getUTCDate(), 2)
  const month = zeroPad(date.getMonth() + 1, 2)
  const year = date.getFullYear()

  return `${year}-${month}-${days}`;
}

export function zeroPad(n: number, d: number) {

  let zeros = "";
  let limit = Math.max(0, d - 1 - (n ? Math.floor(Math.log10(n)) : 0))

  for(let i = 0; i < limit; i++)
    zeros += "0"

  return zeros + n.toString()
}

export type ResourceListMode = "discover" | "my-resources" | "manage-resources"

/** The current list mode, derived from the URL: own resources (`user_id` = current user), admin management (`manage=true`), or plain discovery. */
export function resourceListMode(params: URLSearchParams, session: SessionInfo): ResourceListMode {
  if (params.get("manage") === "true" && session.isAdmin())
    return "manage-resources"

  const userId = params.get("user_id")
  if (userId && session.userId && userId === session.userId)
    return "my-resources"

  return "discover"
}

export function canManageResources(mode: ResourceListMode): boolean {
  return mode !== "discover"
}

export function resourceSelectionToParams(selection: ResourceSelection, offset: number, n: number): FindResourcesParams {
  const duration= selection.duration
  const uploadAge = selection.uploadAge
  const resolution = selection.resolution
  const nowMillis = Date.now()

  const sort = selection.sort.field === "random"
    ? `random-${selection.sort.seed}`
    : `${selection.sort.field}-${selection.sort.direction}`;

  return {
    offset: offset,
    n: n,
    q: selection.query,
    tag: selection.untagged ? undefined : (selection.tags?.length ? selection.tags : undefined),
    untagged: selection.untagged || undefined,
    streamable: selection.streamable,
    no_thumbnail: selection.noThumbnail || undefined,
    content_type: selection.contentTypes?.length ? selection.contentTypes : undefined,
    user_id: selection.userId,
    sort: sort,
    as_of: selection.sort.field === "random" ? asOfForSeed(selection.sort.seed) : undefined,
    min_res: resolution?.direction === "min" ? resolution.value : undefined,
    max_res: resolution?.direction === "max" ? resolution.value : undefined,
    d: duration ? rangeAsParameter([duration.direction === "min" ? duration.value * 1000 : undefined, duration.direction === "max" ? duration.value * 1000 : undefined]) : undefined,
    u: uploadAge ? rangeAsParameter([uploadAge.direction === "max" ? nowMillis - uploadAge.value * 1000 : undefined, uploadAge.direction === "min" ? nowMillis - uploadAge.value * 1000 : undefined]) : undefined
  }
}

export function boundedRatioBox(maxWidth: string, maxHeight: string, ratio: number): CSSProperties {
  return {
    width: `min(${maxWidth}, ${maxHeight} * ${ratio})`,
    height: `min(${maxHeight}, ${maxWidth} * 1 / ${ratio})`
  }
}

/** Number of columns that fit when every grid cell targets the given width. */
export const gridColumnsForWidth = (cellWidth: number, width: number = window.innerWidth) => {
  return Math.max(1, Math.round(width / Math.max(1, cellWidth)))
}

const aspectRatioValues: Record<GridAspectRatio, number> = {
  '2/1': 2,
  '16/9': 16 / 9,
  '3/2': 1.5,
  '5/4': 5 / 4,
  '1/1': 1,
  'golden': 1.61803,
}

export const cssAspectRatio = (ratio: GridAspectRatio, orientation: GridOrientation): string => {
  const landscape = aspectRatioValues[ratio] ?? (16 / 9)
  const value = orientation === 'portrait' ? 1 / landscape : landscape
  return `${value}`
}
