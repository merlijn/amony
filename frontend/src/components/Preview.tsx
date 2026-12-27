import React, {CSSProperties, useContext, useState} from 'react';
import {
  canManageResources,
  dateMillisToString,
  durationInMillisToString,
  labelForResolution,
  resourceListMode,
  titleFromPath
} from "../api/Util";
import {useLocation} from "react-router-dom";
import {canBrowserPlayVideoType} from "../api/MediaFormat";
import FragmentsPlayer from "./common/FragmentsPlayer";
import './Preview.scss';
import {ErrorBoundary} from "react-error-boundary";
import {SessionContext} from "../api/Constants";
import {useAppConfig} from "../api/ConfigContext";
import {thumbnailUrl} from "../api/ResourceUrls";
import {ResourceDto} from "../api/generated";
import LazyImage from "./common/LazyImage";
import {FiAlertCircle, FiAlertTriangle, FiInfo} from "react-icons/fi";
import {MdDelete} from "react-icons/md";
import DeleteResourceDialog from "./dialogs/DeleteResourceDialog";
import ResourceDetailsDialog from "./dialogs/ResourceDetailsDialog";
import FixStreamabilityDialog from "./dialogs/FixStreamabilityDialog";

export type PreviewProps = {
  resource: ResourceDto,
  options: PreviewOptions,
  /** CSS width of the media slot, used to pick an appropriately sized thumbnail and preview clip. */
  mediaWidthPx: number,
  onClick: (v: ResourceDto) => any,
}

export type PreviewOptions = {
  showPreviewOnHover: boolean,
  showPreviewOnHoverDelay?: number,
  showInfoBar: boolean,
  showDates: boolean,
  showDuration: boolean,
  showResolution: boolean,
  aspectRatio?: string,
}

const Preview = (props: PreviewProps) => {
  const resource = props.resource
  const [isHovering, setIsHovering] = useState(false)
  const [showDeleteDialog, setShowDeleteDialog] = useState(false)
  const [showDetailsDialog, setShowDetailsDialog] = useState(false)
  const [showFixDialog, setShowFixDialog] = useState(false)
  const [isFixed, setIsFixed] = useState(false)

  const durationStr = durationInMillisToString(resource.contentMeta.duration)

  const mediaTitle  = resource.title || titleFromPath(resource.path)
  const isVideo   = resource.contentType.startsWith("video")
  const session = useContext(SessionContext)
  const location = useLocation()
  const canManage = canManageResources(resourceListMode(new URLSearchParams(location.search), session))
  const config  = useAppConfig()
  const isUnsupportedVideo = isVideo && !canBrowserPlayVideoType(resource.contentType)
  const isUnstreamable     = isVideo && resource.contentMeta.streamable === false && !isFixed

  const titlePanel =
      <div className = "preview-info-bar">
        <span className="media-title" title={mediaTitle}>{mediaTitle}</span>
        { props.options.showDates && <span className="media-date">{dateMillisToString(resource.timeAdded)}</span> }
      </div>

  const overlay =
      <div className="preview-overlay">
        { props.options.showResolution && <div className="preview-quality-overlay">{labelForResolution(resource.contentMeta.height)}</div> }
        { (isVideo && props.options.showDuration) && <div className="duration-overlay">{durationStr}</div> }
        { isHovering && canManage && <div className="preview-icon-stack">
          <div className="preview-icon-button" onClick={(e) => { e.stopPropagation(); setShowDetailsDialog(true) }}><FiInfo /></div>
          <div className="preview-icon-button" onClick={(e) => { e.stopPropagation(); setShowDeleteDialog(true) }}><MdDelete /></div>
        </div> }
        { (isUnsupportedVideo || isUnstreamable) &&
          <div className="preview-warning-badges">
            { isUnsupportedVideo && <div className="preview-unsupported-overlay" title="Your browser cannot play this format"><FiAlertCircle /></div> }
            { isUnstreamable &&
              <div
                className = "preview-unstreamable-overlay"
                title     = { session.isAdmin() ? "Not optimized for streaming - click to fix" : "Not optimized for streaming" }
                style     = { session.isAdmin() ? { cursor: "pointer" } : undefined }
                onClick   = { session.isAdmin() ? (e) => { e.stopPropagation(); setShowFixDialog(true) } : undefined }>
                <FiAlertTriangle />
              </div> }
          </div> }
      </div>

  const thumbnailSrc = thumbnailUrl(resource, config, props.mediaWidthPx)

  const primaryThumbnail =
      <LazyImage
        loadImage = { () =>
          <img
              src       = { thumbnailSrc }
              alt       = "an image"
              onClick   = { () => props.onClick(props.resource) }
              className = { `preview-thumbnail preview-media` }
          />
        }
      />

  const videoPreview =
      <FragmentsPlayer
          key        = { `video-preview-${props.resource.resourceId}` }
          className  = { `preview-video preview-media` }
          onClick    = { () => props.onClick(props.resource) }
          fragments  = { props.resource.clips }
          boxWidthPx = { props.mediaWidthPx } />

  const mediaContainerStyle = props.options.aspectRatio
    ? { "--preview-aspect-ratio": props.options.aspectRatio } as CSSProperties
    : undefined

  const preview =
    <ErrorBoundary fallback={ <div /> }>
      <div className    = "preview-media-container"
           style        = { mediaContainerStyle }
           onMouseEnter = { () => props.options.showPreviewOnHover && setIsHovering(true) }
           onMouseLeave = { () => setIsHovering(false) }>
        { primaryThumbnail }
        { isVideo && isHovering && videoPreview }
        { overlay }
      </div>
    </ErrorBoundary>

  return (
      <div className = "preview-resource">
        { preview }
        { props.options.showInfoBar && titlePanel }
        <ResourceDetailsDialog
          resource={props.resource}
          visible={showDetailsDialog}
          onHide={() => setShowDetailsDialog(false)}
        />
        <DeleteResourceDialog
          resource={props.resource}
          visible={showDeleteDialog}
          onDeleted={() => setShowDeleteDialog(false)}
          onHide={() => setShowDeleteDialog(false)}
        />
        <FixStreamabilityDialog
          resource={props.resource}
          visible={showFixDialog}
          onFixed={() => { setIsFixed(true); setShowFixDialog(false) }}
          onHide={() => setShowFixDialog(false)}
        />
      </div>
  )
}

export default Preview
