export type ThresholdDirection = 'min' | 'max'

export type ThresholdFilter = {
  value: number
  direction: ThresholdDirection
}

export type ContentTypeGroup = 'image' | 'video' | 'other'

export type ResourceSelection = {
  query?: string
  playlist?: string
  tags?: string[]
  untagged?: boolean
  streamable?: boolean
  noThumbnail?: boolean
  contentTypes?: ContentTypeGroup[]
  userId?: string
  manage?: boolean
  duration?: ThresholdFilter
  uploadAge?: ThresholdFilter
  resolution?: ThresholdFilter
  sort: Sort
}

export type MediaView = 'grid' | 'list'

export type Resolution = {
  value: number,
  label: string,
  qualityLabel?: string
}

export type SortField = 'title' | 'date_added' | 'duration' | 'size'
export type SortDirection = 'asc' | 'desc'

export type RegularSort = {
  field: SortField
  direction: SortDirection
}

export type RandomSort = {
  field: 'random'
  seed: string
}

export type Sort = RegularSort | RandomSort

export type SessionInfo = {
  userId: string | null
  displayName: string | null
  email: string | null
  roles: string[]
  isLoggedIn: () => boolean
  isAdmin: () => boolean
}
