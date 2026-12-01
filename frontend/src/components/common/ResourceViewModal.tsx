import React, {CSSProperties, useContext, useEffect, useLayoutEffect, useRef, useState} from "react";
import {isMobile} from "react-device-detect";
import {boundedRatioBox} from "../../api/Util";
import './ResourceViewModal.css';
import * as Dialog from "@radix-ui/react-dialog";
import './Dialog.scss';
import '@videojs/react/video/skin.css';
import {useContainer} from "@videojs/react";
import {Video, VideoPlayer, VideoSkin, usePlayer} from "@videojs/react/video";
import {ResourceDto} from "../../api/generated";
import {resourceContentUrl, timelineThumbnailsUrl} from "../../api/ResourceUrls";
import ThumbnailEditor from "./ThumbnailEditor";
import {useEventBus} from "./EventBus";
import {SessionContext} from "../../api/Constants";
import {useAppConfig} from "../../api/ConfigContext";

const InitialVolume = ({volume}: { volume: number }) => {
  const volumeAvailability = usePlayer((state) => state.volumeAvailability)
  const setVolume = usePlayer((state) => state.setVolume)

  useEffect(() => {
    if (volumeAvailability === 'available') setVolume(volume)
  }, [volumeAvailability, setVolume, volume])

  return null
}

// Keep the keyboard focus ring off mouse interaction, since the container is focused programmatically.
const PointerFocusSuppression = () => {
  const container = useContainer()

  useLayoutEffect(() => {
    if (!container) return

    container.setAttribute('data-pointer-focus', '')
    const onPointerDown = () => container.setAttribute('data-pointer-focus', '')
    const onKeyDown = () => container.removeAttribute('data-pointer-focus')

    container.addEventListener('pointerdown', onPointerDown, true)
    container.addEventListener('keydown', onKeyDown, true)
    return () => {
      container.removeEventListener('pointerdown', onPointerDown, true)
      container.removeEventListener('keydown', onKeyDown, true)
      container.removeAttribute('data-pointer-focus')
    }
  }, [container])

  return null
}

const ResourceViewModal = (props: { resource?: ResourceDto, onHide: () => void }) => {

  let player = useRef<HTMLVideoElement>(null)
  let [src, setSrc] = useState('');
  let [resource, setResource] = useState<ResourceDto | undefined>(props.resource);
  let eventBus = useEventBus()
  const session = useContext(SessionContext)
  const config = useAppConfig()

  // show modal video player
  useEffect(() => {
    setResource(props.resource);
    setSrc(props.resource ? resourceContentUrl(props.resource) : '')
  }, [props.resource]);

  const modalSize = (v: ResourceDto): CSSProperties => {
    return boundedRatioBox(isMobile ? "100vw" : "75vw", "75vh", v.contentMeta.width / v.contentMeta.height)
  }

  let isVideo = resource?.contentType.startsWith("video") || false
  let isImage = resource?.contentType.startsWith("image") || false

  const thumbnails = isVideo && resource ? timelineThumbnailsUrl(resource, config) : undefined

  const onHide = () => {
    player.current?.pause()
    props.onHide()
  }

  return (
      <Dialog.Root open={resource !== undefined} onOpenChange={(open) => { if (!open) onHide() }}>
        <Dialog.Portal>
          <Dialog.Overlay className="dialog-overlay" />
          <Dialog.Content className="dialog-content">
            <div className="video-modal-content" style = { resource && modalSize(resource)}>
              <VideoPlayer title = { resource?.title }>
                { isVideo &&
                  <VideoSkin className = "player">
                    <Video
                      src = { src }
                      playsInline
                      autoPlay
                      mediaRef = { player }
                    >
                      { thumbnails && <track kind="metadata" label="thumbnails" src={thumbnails} default /> }
                    </Video>
                  </VideoSkin>
                }
                { isVideo && <InitialVolume volume = { 0.4 } /> }
                { isVideo && <PointerFocusSuppression /> }
                { session.isAdmin() && isVideo && resource &&
                  <ThumbnailEditor
                    resource = { resource }
                    player = { player }
                    onResourceUpdated = { (updated) => {
                        setResource(updated)
                        eventBus.emit("resource-updated", updated)
                      }
                    }
                  />
                }
              </VideoPlayer>
              { isImage &&  <img style = {{ width: "100%", height: "100%", visibility : isImage ? "visible" : "hidden" }} src = { src }/> }
            </div>
          </Dialog.Content>
        </Dialog.Portal>
      </Dialog.Root>
  );
}


export default ResourceViewModal
