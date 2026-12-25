import React, {useEffect, useState} from "react";
import {createPortal} from "react-dom";
import {MdPhotoCamera} from "react-icons/md";
import {usePlayer} from "@videojs/react/video";
import {getResourceById, ResourceDto, updateThumbnailTimestamp} from "../../api/generated";
import {useAppConfig} from "../../api/ConfigContext";
import {useResizeObserver} from "../../api/ReactUtils";
import {thumbnailUrl} from "../../api/ResourceUrls";
import FragmentsPlayer from "./FragmentsPlayer";
import './ThumbnailEditor.scss';

interface ThumbnailEditorProps {
  resource: ResourceDto;
  player: React.RefObject<HTMLVideoElement | null>;
  onResourceUpdated: (resource: ResourceDto) => void;
}

interface ThumbnailPreviewProps {
  resource: ResourceDto;
  onClose: () => void;
}

const ThumbnailPreview = ({resource, onClose}: ThumbnailPreviewProps) => {
  const [isHovering, setIsHovering] = useState(false);
  const config = useAppConfig();
  const {ref: previewRef, width: previewWidthPx} = useResizeObserver<HTMLDivElement>();
  const thumbnail = previewWidthPx !== undefined ? thumbnailUrl(resource, config, previewWidthPx) : undefined;
  const aspectRatioCss = { aspectRatio: `${resource.contentMeta.width} / ${resource.contentMeta.height}` };

  return (
    <div
      className = "thumbnail-editor-preview-container expanded"
      onMouseEnter = { () => setIsHovering(true) }
      onMouseLeave = { () => setIsHovering(false) }
    >
      <div ref = { previewRef } style = { aspectRatioCss } className= "thumbnail-editor-preview expanded" onClick={onClose}>
        {thumbnail && (
          <img
            src={thumbnail}
            alt="thumbnail"
            className="thumbnail-editor-img"
          />
        )}
        { isHovering && previewWidthPx !== undefined && (
          <FragmentsPlayer
            className  = "thumbnail-editor-video"
            fragments  = { resource.clips }
            boxWidthPx = { previewWidthPx }
          />
        )}
      </div>
    </div>
  );
}

const ThumbnailEditor = ({resource, player, onResourceUpdated}: ThumbnailEditorProps) => {

  const [expanded, setExpanded] = useState(false);
  const [saving, setSaving] = useState(false);
  const [controlsTarget, setControlsTarget] = useState<Element | null>(null);
  const requestControlsLock = usePlayer((state) => state.requestControlsLock);

  useEffect(() => {
    const skin = player.current?.closest(".video-skin");
    setControlsTarget(skin?.querySelector(".video-controls-primary") ?? null);
  }, [player, resource.resourceId]);

  // Keep the player controls pinned while the thumbnail editor is open.
  useEffect(() => {
    if (!expanded) return;
    return requestControlsLock();
  }, [expanded, requestControlsLock]);

  const toggleExpanded = () => {
    if (!expanded) {
      if (player.current) {
        if (resource.thumbnailTimestamp !== undefined) {
          player.current.currentTime = resource.thumbnailTimestamp / 1000;
        }
        player.current.pause();
      }
      setExpanded(true);
    }
    else
      setExpanded(false);
  }

  const onClose = () => {
    setExpanded(false);
  }

  const forwards = (amount: number) => {
    if (player.current) {
      player.current.pause();
      player.current.currentTime = player.current.currentTime + amount;
    }
  }

  const updateThumbnailTS = () => {
    if (player.current && !saving) {
      setSaving(true);
      updateThumbnailTimestamp(
        resource.bucketId,
        resource.resourceId,
        {timestampInMillis: Math.trunc(player.current.currentTime * 1000)}
      ).then(() => {
        getResourceById(resource.bucketId, resource.resourceId).then(updated => {
          onResourceUpdated(updated);
          setSaving(false);
        });
      }).catch(() => setSaving(false));
    }
  }

  const fps = resource.contentMeta.fps;

  return (
    <>
      {controlsTarget && createPortal(
        <button
          type="button"
          className="media-button"
          aria-label="Edit thumbnail"
          aria-expanded={expanded}
          title="Edit thumbnail"
          onClick={toggleExpanded}
        >
          <MdPhotoCamera className="media-button-icon" />
        </button>,
        controlsTarget
      )}
      <div className={`thumbnail-editor-controls ${expanded ? "thumbnail-editor-controls-visible" : ""}`}>
        <button className="te-btn" onClick={() => forwards(-1)}>-1s</button>
        <button className="te-btn" onClick={() => forwards(-0.1)}>-.1s</button>
        <button className="te-btn" onClick={() => forwards(-(1 / fps))}>-1f</button>
        <button className="te-btn te-btn-save" onClick={updateThumbnailTS} disabled={saving}>
          {saving ? '...' : 'Set'}
        </button>
        <button className="te-btn" onClick={() => forwards(1 / fps)}>+1f</button>
        <button className="te-btn" onClick={() => forwards(0.1)}>+.1s</button>
        <button className="te-btn" onClick={() => forwards(1)}>+1s</button>
        <button className="te-btn te-btn-close" onClick={onClose}>✕</button>
      </div>
      {expanded && <ThumbnailPreview resource={resource} onClose={onClose} />}
    </>
  );
}

export default ThumbnailEditor;
