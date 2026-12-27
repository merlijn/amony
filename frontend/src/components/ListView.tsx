import React, {CSSProperties, useContext, useEffect, useMemo, useRef, useState} from "react"
import {FaSort} from "react-icons/fa"
import {FiEdit} from "react-icons/fi"
import {ResourceSelection, SortField} from "../api/Model"
import {dateMillisToString, formatByteSize, resourceSelectionToParams, titleFromPath} from "../api/Util"
import './ListView.scss'
import InfiniteScroll from "./common/InfiniteScroll"
import {SessionContext, useSortParam} from "../api/Constants"
import {useNavigate} from "react-router-dom"
import TagsBar from "./common/TagsBar"
import {MdDelete, MdMovieEdit, MdVisibility} from "react-icons/md";
import {FaHashtag} from "react-icons/fa6";
import {
  findResources,
  FindResourcesParams,
  ResourceDto,
  SearchResponseDto,
  updateUserMetaData,
  UserMetaDto
} from "../api/generated";
import LazyImage from "./common/LazyImage";
import TextField from "./forms/TextField";
import ChoiceOption from "./forms/ChoiceOption";
import {useAppConfig} from "../api/ConfigContext";
import {thumbnailUrl} from "../api/ResourceUrls";
import BulkUpdateTagsDialog from "./dialogs/BulkUpdateTagsDialog";
import BulkUpdateVisibilityDialog from "./dialogs/BulkUpdateVisibilityDialog";
import DeleteResourceDialog from "./dialogs/DeleteResourceDialog";
import ResourceDetailsDialog from "./dialogs/ResourceDetailsDialog";
import {usePrefs} from "../api/Prefs";
import {useListener} from "../api/ReactUtils";
import {useEventListener} from "./common/EventBus";

type ListProps = {
  selection: ResourceSelection
  onClick: (v: ResourceDto) => any
}

const initialSearchResult: SearchResponseDto = { offset: 0, total: 0, results: [], tags: [] }
const rowHeight = 36

/** A hover preview may use at most this fraction of the visible table's width and height. */
const previewFraction = 0.4
/** Below this size the preview would not be meaningfully larger than a row thumbnail, so it is skipped. */
const minPreviewSizePx = 120

type HoverPreview = {
  resource: ResourceDto
  atBottom: boolean
  boxWidthPx: number
}

/** Small fixed-size thumbnail used in the list rows (54x36 CSS px). */
const ListThumbnail = ({resource}: {resource: ResourceDto}) => {
  const config = useAppConfig()
  const thumbnail = thumbnailUrl(resource, config, 54)

  return (
    <LazyImage
      loadImage = { () =>
        <img
          src       = { thumbnail }
          alt       = "an image"
          className = "list-thumbnail-img"
        />
      }
    />
  )
}

const ListView = (props: ListProps) => {

  const [searchResult, setSearchResult] = useState(initialSearchResult);
  const [isFetching, setIsFetching] = useState(false)
  const [fetchMore, setFetchMore] = useState(true)
  const [selectedItems, setSelectedItems] = useState<Array<number>>([])

  const [showBulkTagModal, setShowBulkTagModal] = useState(false)
  const [showBulkVisibilityModal, setShowBulkVisibilityModal] = useState(false)
  const [resourceToDelete, setResourceToDelete] = useState<ResourceDto | undefined>(undefined)
  const [resourceDetails, setResourceDetails] = useState<ResourceDto | undefined>(undefined)

  const [hoverPreview, setHoverPreview] = useState<HoverPreview | undefined>(undefined)
  const [previewVisible, setPreviewVisible] = useState(false)
  const [skipSlide, setSkipSlide] = useState(false)
  const placedRef = useRef(false)
  const listRef = useRef<HTMLDivElement>(null)
  const listViewRef = useRef<HTMLDivElement>(null)
  const headerRef = useRef<HTMLTableSectionElement>(null)
  const hoveredRowRef = useRef<{ resource: ResourceDto, row: HTMLTableRowElement } | undefined>(undefined)
  const pointerRef = useRef<{ x: number, y: number } | undefined>(undefined)
  const scrollEndRef = useRef<number | undefined>(undefined)
  const scrollingRef = useRef(false)
  const lastScrollTopRef = useRef(0)

  const navigate = useNavigate();
  const session = useContext(SessionContext)
  const canManage = (!!props.selection.userId && props.selection.userId === session.userId) ||
    (!!props.selection.manage && session.isAdmin())
  const config = useAppConfig()
  const [prefs, updatePrefs] = usePrefs()
  const defaultAction = prefs.listView.defaultAction
  const showHoverPreview = prefs.listView.showHoverPreview

  const previewStateRef = useRef({ showHoverPreview, previewVisible })
  previewStateRef.current = { showHoverPreview, previewVisible }

  const resultsRef = useRef(searchResult.results)
  resultsRef.current = searchResult.results

  useEffect(() => {
    if (!showHoverPreview)
      setPreviewVisible(false)
  }, [showHoverPreview])

  useEffect(() => () => {
    if (scrollEndRef.current !== undefined)
      window.clearTimeout(scrollEndRef.current)
  }, [])

  // The first appearance fades in without sliding; later placement changes animate.
  useEffect(() => {
    if (!skipSlide)
      return

    const id = requestAnimationFrame(() => setSkipSlide(false))
    return () => cancelAnimationFrame(id)
  }, [skipSlide])

  const rowIntersectsPreview = (row: DOMRect, atBottom: boolean) => {
    const view = listViewRef.current
    if (!view)
      return false

    const viewRect = view.getBoundingClientRect()
    const width    = viewRect.width * previewFraction
    const height   = viewRect.height * previewFraction
    const header   = headerRef.current?.getBoundingClientRect().height ?? 0
    const left     = viewRect.right - width
    const top      = atBottom ? viewRect.bottom - height : viewRect.top + header

    return row.left < viewRect.right &&
      row.right > left &&
      row.top < top + height &&
      row.bottom > top
  }

  const placePreview = (resource: ResourceDto, row: HTMLTableRowElement) => {
    const scroller = listRef.current
    if (!scroller)
      return

    const { width, height } = scroller.getBoundingClientRect()
    const boxWidthPx = width * previewFraction

    if (boxWidthPx < minPreviewSizePx || height * previewFraction < minPreviewSizePx) {
      setPreviewVisible(false)
      return
    }

    const rowRect = row.getBoundingClientRect()
    const firstPlacement = !placedRef.current
    placedRef.current = true

    if (firstPlacement)
      setSkipSlide(true)

    setHoverPreview(previous => {
      // Start at the bottom and flip whenever the hovered row would be covered.
      const atBottom = previous
        ? rowIntersectsPreview(rowRect, previous.atBottom) ? !previous.atBottom : previous.atBottom
        : !rowIntersectsPreview(rowRect, true)

      return { resource, boxWidthPx, atBottom }
    })
    setPreviewVisible(true)
  }

  // Keep the preview while scrolling, then update it to the row under the pointer.
  const handleListScroll = () => {
    scrollingRef.current = true
    lastScrollTopRef.current = listRef.current?.scrollTop ?? lastScrollTopRef.current

    if (scrollEndRef.current !== undefined)
      window.clearTimeout(scrollEndRef.current)

    scrollEndRef.current = window.setTimeout(() => {
      scrollEndRef.current = undefined
      scrollingRef.current = false

      const { showHoverPreview, previewVisible } = previewStateRef.current
      const pointer = pointerRef.current
      if (!showHoverPreview || !previewVisible || !pointer)
        return

      const row = document.elementFromPoint(pointer.x, pointer.y)?.closest<HTMLTableRowElement>("tbody tr")
      const resource = row ? resultsRef.current[row.sectionRowIndex] : undefined
      if (!row || !resource)
        return

      hoveredRowRef.current = { resource, row }
      placePreview(resource, row)
    }, 150)
  }

  const showPreview = (resource: ResourceDto, row: HTMLTableRowElement) => {
    hoveredRowRef.current = { resource, row }

    // A scroll can move a new row under the pointer before its scroll event is
    // dispatched, so also detect it by the position change itself.
    const scroller = listRef.current
    if (scroller && scroller.scrollTop !== lastScrollTopRef.current) {
      handleListScroll()
      return
    }

    if (showHoverPreview && !scrollingRef.current)
      placePreview(resource, row)
  }

  // Space toggles the preview; enabling it applies to the row that is already hovered.
  useListener('keydown', (event: KeyboardEvent) => {
    if (event.code !== 'Space' || event.repeat || event.altKey || event.ctrlKey || event.metaKey || event.shiftKey)
      return

    const target = event.target
    if (target instanceof HTMLElement && target.closest('input, textarea, select, button, a, video, audio, [contenteditable="true"], [role="dialog"]'))
      return

    event.preventDefault()
    updatePrefs({listView: {...prefs.listView, showHoverPreview: !showHoverPreview}})

    if (showHoverPreview) {
      setPreviewVisible(false)
    } else {
      const hovered = hoveredRowRef.current
      if (hovered)
        placePreview(hovered.resource, hovered.row)
    }
  })

  const handleDefaultAction = (resource: ResourceDto) => {
    if (defaultAction === 'show-info')
      setResourceDetails(resource)
    else
      props.onClick(resource)
  }

  const selectedResources = useMemo(
    () => selectedItems
      .map(index => searchResult.results[index])
      .filter((resource): resource is ResourceDto => resource !== undefined),
    [selectedItems, searchResult.results]
  )

  const fetchData = (previous: Array<ResourceDto>) => {

    const offset = previous.length
    const n      = offset === 0 ? Math.ceil(window.outerHeight / rowHeight) : 32;

    if (n > 0 && fetchMore) {

      const params: FindResourcesParams = resourceSelectionToParams(props.selection, offset, n)

      findResources(params).then(response => {

        const videos = [...previous, ...response.results]

        if (videos.length >= response.total)
          setFetchMore(false)

        setIsFetching(false);
        setSearchResult({...response, results: videos});
      });
    }
  }

  const [sort, setSort] = useSortParam()

  const toggleSort = (field: SortField) => {
    if (sort.field === field) {
      setSort({ field, direction: sort.direction === 'asc' ? 'desc' : 'asc' })
    } else {
      setSort({ field, direction: 'asc' })
    }
  }

  useEffect(() => {
    setSearchResult(initialSearchResult)
    setIsFetching(true)
    setFetchMore(true)
  }, [props.selection])

  useEffect(() => { if (isFetching && fetchMore) fetchData(searchResult.results); }, [isFetching]);

  useEffect(() => {
    setSelectedItems(previous => previous.filter(index => index < searchResult.results.length))
  }, [searchResult.results.length])

  const toggle = (index: number)=>  {
    if (canManage) {
      setSelectedItems(prev => {
        const i = prev.indexOf(index)
        if (i > -1) {
          return prev.filter((v) => v !== index)
        } else {
          return [...prev, index]
        }
      })
    }
  }

  const toggleAll = (checked: boolean) => {
    if (!canManage) return

    if (checked) {
      setSelectedItems(searchResult.results.map((_, idx) => idx))
    } else {
      setSelectedItems([])
    }
  }

  const openBulkTagModal = () => { setShowBulkTagModal(true) }
  const closeBulkTagModal = () => { setShowBulkTagModal(false) }

  const openBulkVisibilityModal = () => { setShowBulkVisibilityModal(true) }
  const closeBulkVisibilityModal = () => { setShowBulkVisibilityModal(false) }

  const handleBulkVisibilityUpdated = (visibility: string) => {
    if (selectedResources.length === 0) {
      setShowBulkVisibilityModal(false)
      return
    }

    const selectedIds = new Set(selectedResources.map(resource => resource.resourceId))

    setSearchResult(previous => ({
      ...previous,
      results: previous.results.map(resource =>
        selectedIds.has(resource.resourceId) ? { ...resource, visibility } : resource
      )
    }))

    setSelectedItems([])
    setShowBulkVisibilityModal(false)
  }

  const handleBulkTagsUpdated = (result: { tagsAdded: string[]; tagsRemoved: string[] }) => {
    if (selectedResources.length === 0) {
      setShowBulkTagModal(false)
      return
    }

    const selectedIds = new Set(selectedResources.map(resource => resource.resourceId))

    setSearchResult(previous => ({
      ...previous,
      results: previous.results.map(resource => {
        if (!selectedIds.has(resource.resourceId)) {
          return resource
        }
        const tagSet = new Set(resource.tags)
        result.tagsRemoved.forEach(tag => tagSet.delete(tag))
        result.tagsAdded.forEach(tag => tagSet.add(tag))
        return {
          ...resource,
          tags: Array.from(tagSet).sort((a, b) => a.localeCompare(b))
        }
      })
    }))

    setSelectedItems([])
    setShowBulkTagModal(false)
  }

  const handleResourceDeleted = (resource: ResourceDto) => {
    setResourceToDelete(undefined)
    setSearchResult(previous => ({
      ...previous,
      total: previous.total - 1,
      results: previous.results.filter(r => r.resourceId !== resource.resourceId)
    }))
  }

  useEventListener('resource-updated', (updated) => {
    setSearchResult(previous => ({
      ...previous,
      results: previous.results.map(r => r.resourceId === updated.resourceId ? updated : r)
    }))
  })

  // useEventListener('resource-deleted', handleResourceDeleted)

  const allSelected = selectedItems.length > 0 && selectedItems.length === searchResult.results.length && searchResult.results.length > 0

  const headers =
    <tr key="row-header" className="list-row">
      <th className="list-header-thumbnail">
        { canManage && (
          <ChoiceOption
            type="checkbox"
            checked={allSelected}
            onChange={() => toggleAll(!allSelected)}
          />
        ) }
      </th>
      <th className="list-header-title"><span>Title</span>
        <FaSort className="column-sort-icon" onClick={() => toggleSort("title")}/>
      </th>
      <th className="list-header-tags"><span>Tags</span></th>
      <th className="list-header-date"><span>Date</span>
        <FaSort className="column-sort-icon" onClick={() => toggleSort("date_added")}/>
      </th>
      <th className="list-header-size"><span>Size</span>
        <FaSort className="column-sort-icon" onClick={() => toggleSort("size")}/>
      </th>
      <th className="list-header-resolution last-column"><span>Quality</span>
        {/* <FaSort className="column-sort-icon" onClick = { () => toggleSort("resolution") } /> */}
        {/* <BsThreeDotsVertical className="list-menu-icon" /> */}
      </th>
    </tr>

  const actionBar =
    <tr key="row-header" className="list-row">
      <th className="list-header-thumbnail">
        <ChoiceOption
          type="checkbox"
          checked={allSelected}
          onChange={() => toggleAll(!allSelected)}
        />
      </th>
      <th className = "list-header-actionbar last-column" colSpan={5}>
        <FaHashtag className= "action-bar-item" title="Update tags" onClick = { openBulkTagModal } />
        <MdVisibility className= "action-bar-item" title="Update visibility" onClick = { openBulkVisibilityModal } />
        <MdDelete className = "action-bar-item" />
      </th>
    </tr>

  const colGroup =
    <colgroup key="row-column-width-spacer" style ={ {height: 0 } }>
      <col style={{width: 62}}></col>
      <col style={{width: "60%"}}></col>
      <col style={{width: "30%"}}></col>
      <col style={{width: 110}}></col>
      <col style={{width: 100}}></col>
      <col style={{width: 70}}></col>
    </colgroup>

  return (
    <>
      <div
        className    = "list-view"
        ref          = { listViewRef }
        onMouseMove  = { (e) => { pointerRef.current = { x: e.clientX, y: e.clientY } } }
        onMouseLeave = { () => { pointerRef.current = undefined; hoveredRowRef.current = undefined; setPreviewVisible(false) } }>
      <InfiniteScroll
        className="list-container"
        ref={listRef}
        onScroll={handleListScroll}
        fetchContent={() => {
          if (!isFetching && fetchMore) setIsFetching(true);
            fetchData(searchResult.results)
        }}
      >
      <table className="list-table">
      { colGroup }
      <thead ref={headerRef} onMouseEnter={() => { hoveredRowRef.current = undefined; setPreviewVisible(false) }}>
        {selectedItems.length > 0 ? actionBar : headers}
      </thead>
      <tbody>
      {/*<tr key="row-spacer" style = { { height : 4 } } />*/}
        {
          searchResult.results.map((resource, index) => {
            const isSelected = selectedItems.indexOf(index) > -1
            return (
              <tr
                key={`row-${resource.resourceId}`}
                className="list-row"
                onClick={() => handleDefaultAction(resource)}
                onMouseEnter={(e) => showPreview(resource, e.currentTarget)}
              >
                <td
                  key="thumbnail"
                  className="list-thumbnail"
                  onClick={canManage ? (e) => { e.stopPropagation(); toggle(index) } : undefined}
                >
                  <div
                    className={[
                      "list-thumbnail-wrapper",
                      canManage && "list-thumbnail-wrapper--selectable",
                      isSelected && "list-thumbnail-wrapper--selected",
                    ].filter(Boolean).join(" ")}
                  >
                    <ListThumbnail resource={resource} />
                    {canManage && (
                      <div className="list-thumbnail-select-overlay" aria-hidden="true">
                        <input type="checkbox" checked={isSelected} readOnly tabIndex={-1} />
                      </div>
                    )}
                  </div>
                </td>

                <TitleCell mediaResource={resource} canEdit={canManage} />

                <TagsCell resource={resource} canEdit={canManage}/>

                <td key="date" className="list-cell list-date">
                  {dateMillisToString(resource.timeAdded)}
                </td>

                <td key="size" className="list-cell list-size">
                  {formatByteSize(resource.sizeInBytes, 1)}
                </td>

                <td key="resolution" className="list-cell list-resolution last-column">
                  <div className="cell-wrapper">
                    {
                      canManage &&
                        <div className="media-actions">
                            <MdDelete className="delete-action" onClick={(e) => { e.stopPropagation(); setResourceToDelete(resource) }}/>
                        </div>
                    }
                    {`${resource.contentMeta.height}p`}
                  </div>

                </td>
              </tr>
            );
          })
        }
        </tbody>
        </table>
      </InfiniteScroll>

      <div
        className = { `list-hover-preview ${(hoverPreview?.atBottom ?? true) ? "at-bottom" : "at-top"} ${skipSlide ? "no-slide" : ""} ${previewVisible && showHoverPreview ? "visible" : ""}` }
        aria-hidden = "true"
      >
        { hoverPreview &&
          <img
            className = "list-hover-preview-image"
            src       = { thumbnailUrl(hoverPreview.resource, config, hoverPreview.boxWidthPx) }
            alt       = ""
          />
        }
      </div>
      </div>

      <BulkUpdateTagsDialog
        visible           = { showBulkTagModal }
        onHide            = { closeBulkTagModal }
        onUpdate          = { handleBulkTagsUpdated }
        selectedResources = { selectedResources }
      />

      <BulkUpdateVisibilityDialog
        visible           = { showBulkVisibilityModal }
        onHide            = { closeBulkVisibilityModal }
        onUpdate          = { handleBulkVisibilityUpdated }
        selectedResources = { selectedResources }
      />

      <DeleteResourceDialog
        resource  = { resourceToDelete }
        visible   = { resourceToDelete !== undefined }
        onDeleted = { handleResourceDeleted }
        onHide    = { () => setResourceToDelete(undefined) }
      />

      <ResourceDetailsDialog
        resource = { resourceDetails }
        visible  = { resourceDetails !== undefined }
        onHide   = { () => setResourceDetails(undefined) }
      />
    </>
  );
}

const TagsCell = (props: {
  resource: ResourceDto, canEdit: boolean }) => {
  const [tags, setTags] = useState(props.resource.tags)

  useEffect(() => { setTags(props.resource.tags) }, [props.resource.tags])

  const updateTags = (newTags: Array<string>) => {
    const meta: UserMetaDto = { title: props.resource.title, description: props.resource.description, tags: newTags }

    updateUserMetaData(props.resource.bucketId, props.resource.resourceId, meta).then(() =>  {
      setTags(newTags)
    })
  }
  return <TagsBar 
            tags = { tags }
            onTagsUpdated = { updateTags }
            showAddTagButton = {props.canEdit}
            showDeleteButton = {props.canEdit} />
}

type TitleCellProps =  { mediaResource: ResourceDto; canEdit: boolean } & React.HTMLProps<HTMLTableCellElement>;

const TitleCell = ({ mediaResource, canEdit, ...elementProps }: TitleCellProps ) => {

  const initialTitle = mediaResource.title || titleFromPath(mediaResource.path)
  const [title, setTitle] = useState(initialTitle)
  const [editTitle, setEditTitle] = useState(false)
  const inputRef = useRef<HTMLInputElement>(null)

  useEffect(() => {
    if (editTitle)
      inputRef?.current?.focus()
  }, [editTitle])

  const updateTitle = (newTitle: string) => {
    const meta: UserMetaDto = { tags: mediaResource.tags, description: mediaResource.description, title: newTitle }

    updateUserMetaData(mediaResource.bucketId, mediaResource.resourceId, meta).then(() =>  {
      setTitle(newTitle)
      setEditTitle(false)
    })
  }

  const style: CSSProperties = editTitle ? { paddingLeft: "3px"} : {}

  return(
    <td style = { style } key="title" className="list-cell list-title" {...elementProps }>
      <div className="cell-wrapper">
        { !editTitle && title }
        { (!editTitle && canEdit) &&
            <FiEdit onClick = { (e) => { e.stopPropagation(); setEditTitle(true); } } className="edit-title" /> }
        { editTitle && 
          <TextField
            ref        = { inputRef } 
            size       = "compact"
            className  = "edit-title-input"
            value      = { title } 
            onClick    = { (e) => e.stopPropagation() }
            onBlur     = { () => { setEditTitle(false) } }
            onChange   = { (e) => { setTitle(e.target.value ) } }
            onKeyPress = { (e) => {
              if (e.key === "Enter") {
                e.preventDefault()
                title && updateTitle(title);
              }
            }}
          />
        }
      </div>
    </td>
  );
}

export default ListView
