import React, {useContext, useEffect, useState} from "react"
import {useLocation, useNavigate} from "react-router-dom"
import {ResourceDto, UserMetaDto, getResourceById, updateUserMetaData} from "../../api/generated"
import * as RadixDialog from "@radix-ui/react-dialog"
import * as Tabs from "@radix-ui/react-tabs"
import "../common/Dialog.scss"
import DialogWindow from "../common/DialogWindow"
import InfoTable, {InfoRow} from "../common/InfoTable"
import Select from "../forms/Select"
import TextField from "../forms/TextField"
import TextArea from "../forms/TextArea"
import TagsBar from "../common/TagsBar"
import {useEventBus} from "../common/EventBus"
import {SessionContext} from "../../api/Constants"
import {buildUrl, copyParams, dateMillisToString, durationInMillisToString, formatByteSize, formatUserId} from "../../api/Util"
import "./ResourceDetailsDialog.scss"

type ResourceDetailsDialogProps = {
  resource: ResourceDto | undefined
  visible: boolean
  onHide: () => void
}

const ResourceDetailsDialog = ({resource, visible, onHide}: ResourceDetailsDialogProps) => {
  const [fullResource, setFullResource] = useState<ResourceDto | undefined>(undefined)
  const [isLoading, setIsLoading] = useState(false)
  const [title, setTitle] = useState("")
  const [description, setDescription] = useState("")
  const [tags, setTags] = useState<Array<string>>([])
  const [visibility, setVisibility] = useState("public")
  const [saveError, setSaveError] = useState(false)
  const [isSaving, setIsSaving] = useState(false)
  const session = useContext(SessionContext)
  const eventBus = useEventBus()
  const navigate = useNavigate()
  const location = useLocation()

  useEffect(() => {
    if (visible && resource) {
      setIsLoading(true)
      getResourceById(resource.bucketId, resource.resourceId)
        .then((res) => {
          setFullResource(res)
          setTitle(res.title ?? "")
          setDescription(res.description ?? "")
          setTags(res.tags)
          setVisibility(res.visibility)
        })
        .catch(() => {
          setFullResource(undefined)
          setTitle(resource.title ?? "")
          setDescription(resource.description ?? "")
          setTags(resource.tags)
          setVisibility(resource.visibility)
        })
        .finally(() => setIsLoading(false))
    }
    // Keyed on bucket/id rather than the resource object identity: parents replace the object
    // after a 'resource-updated' emit, and refetching then would clobber in-progress edits.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [visible, resource?.bucketId, resource?.resourceId])

  const displayResource = fullResource || resource

  if (!displayResource) return null

  const filterByOwner = () => {
    const newParams = copyParams(new URLSearchParams(location.search))
    newParams.set("user_id", displayResource.userId)
    onHide()
    navigate(buildUrl("/search", newParams))
  }

  const isOwner = session.userId === displayResource.userId
  const canEditVisibility = session.isAdmin() || isOwner

  const hasChanges =
    title.trim() !== (displayResource.title ?? "") ||
    description.trim() !== (displayResource.description ?? "") ||
    tags.length !== displayResource.tags.length ||
    tags.some(tag => !displayResource.tags.includes(tag)) ||
    visibility !== displayResource.visibility

  const saveChanges = () => {
    if (!hasChanges || isSaving) return

    const trimmedTitle = title.trim()
    const trimmedDescription = description.trim()
    const meta: UserMetaDto = {
      title: trimmedTitle || undefined,
      description: trimmedDescription || undefined,
      tags,
      visibility
    }

    setSaveError(false)
    setIsSaving(true)
    updateUserMetaData(displayResource.bucketId, displayResource.resourceId, meta)
      .then(() => {
        const updated: ResourceDto = {
          ...displayResource,
          title: meta.title || undefined,
          description: meta.description || undefined,
          tags: meta.tags,
          visibility: meta.visibility ?? displayResource.visibility
        }
        setTitle(meta.title ?? "")
        setDescription(meta.description ?? "")
        setTags(meta.tags)
        setVisibility(updated.visibility)
        setFullResource(updated)
        eventBus.emit('resource-updated', updated)
      })
      .catch(() => setSaveError(true))
      .finally(() => setIsSaving(false))
  }

  const meta = displayResource.contentMeta
  const dateAdded = dateMillisToString(displayResource.timeAdded)
  const dateModified = displayResource.timeLastModified ? dateMillisToString(displayResource.timeLastModified) : undefined
  const durationStr = durationInMillisToString(meta.duration)
  const fileSize = formatByteSize(displayResource.sizeInBytes)

  const editableContent = (
    <InfoTable className="resource-details">
      <InfoRow label="Title">
        {session.isAdmin() ? (
          <TextField
            fullWidth
            value={title}
            maxLength={128}
            disabled={isSaving}
            onChange={(e) => setTitle(e.target.value)}
            onKeyDown={(e) => { if (e.key === "Enter") { e.preventDefault(); saveChanges() } }}
          />
        ) : (displayResource.title || "-")}
      </InfoRow>
      <InfoRow label="Description">
        {session.isAdmin() ? (
          <TextArea
            fullWidth
            value={description}
            rows={3}
            maxLength={1280}
            disabled={isSaving}
            onChange={(e) => setDescription(e.target.value)}
          />
        ) : (displayResource.description || "-")}
      </InfoRow>
      <InfoRow label="Tags">
        {session.isAdmin() ? (
          <TagsBar
            tags={tags}
            onTagsUpdated={(newTags) => setTags(newTags)}
            showAddTagButton={true}
            showDeleteButton={true}
          />
        ) : (displayResource.tags.length > 0 ? displayResource.tags.join(", ") : "-")}
      </InfoRow>
      <InfoRow label="Visibility">
        {canEditVisibility ? (
          <Select value={visibility} disabled={isSaving} onChange={(e) => setVisibility(e.target.value)}>
            <option value="private">private</option>
            <option value="public">public</option>
          </Select>
        ) : (displayResource.visibility)}
      </InfoRow>
    </InfoTable>
  )

  const otherContent = (
    <InfoTable className="resource-details">
      <InfoRow label="Resource ID">{displayResource.resourceId}</InfoRow>
      <InfoRow label="Hash">{displayResource.partialHash || "-"}</InfoRow>
      <InfoRow label="Bucket ID">{displayResource.bucketId}</InfoRow>
      <InfoRow label="Owner">
        {displayResource.ownerDisplayName ? `${displayResource.ownerDisplayName} (` : ""}
        <button type="button" className="owner-filter-link" onClick={filterByOwner}>
          {displayResource.ownerDisplayName ? displayResource.userId : formatUserId(displayResource.userId)}
        </button>
        {displayResource.ownerDisplayName ? ")" : ""}
      </InfoRow>
      <InfoRow label="Path">{displayResource.path}</InfoRow>
      <InfoRow label="File size">{fileSize} ({displayResource.sizeInBytes} bytes)</InfoRow>
      <InfoRow label="Date added">{dateAdded}</InfoRow>
      {dateModified && <InfoRow label="Last modified">{dateModified}</InfoRow>}
      <InfoRow label="Content type">{displayResource.contentType}</InfoRow>
      <InfoRow label="Dimensions">{meta.width} × {meta.height}</InfoRow>
      {meta.fps > 0 && <InfoRow label="FPS">{meta.fps}</InfoRow>}
      <InfoRow label="Duration">{durationStr}</InfoRow>
      {meta.codec && <InfoRow label="Codec">{meta.codec}</InfoRow>}
    </InfoTable>
  )

  const fullMeta = fullResource?.fullMeta as Record<string, unknown> | undefined

  return (
    <RadixDialog.Root open={visible} onOpenChange={(open) => { if (!open) onHide() }}>
      <RadixDialog.Portal>
        <RadixDialog.Overlay className="dialog-overlay" />
        <RadixDialog.Content className="dialog-content-window resource-details-dialog">
          <DialogWindow>
            {isLoading && !fullResource && <div className="resource-details-loading">Loading...</div>}
            {!isLoading && (
              <Tabs.Root className="tabs-root" defaultValue="details">
                <Tabs.List className="tabs-list">
                  <Tabs.Trigger className="tab-trigger" value="details">Details</Tabs.Trigger>
                  {fullMeta && <Tabs.Trigger className="tab-trigger" value="metadata">Metadata</Tabs.Trigger>}
                </Tabs.List>
                <Tabs.Content className="tab-content resource-details-details-tab" value="details">
                  <div className="resource-details-scroll">
                    {editableContent}
                    {otherContent}
                  </div>
                  {(session.isAdmin() || isOwner) && (
                    <div className="resource-details-actions">
                      {saveError && <div className="resource-details-error">Failed to save changes.</div>}
                      <button
                        type="button"
                        className={hasChanges ? "button-primary" : "button-secondary"}
                        disabled={!hasChanges || isSaving}
                        onClick={saveChanges}
                      >
                        {isSaving ? "Saving..." : "Save"}
                      </button>
                    </div>
                  )}
                </Tabs.Content>
                {fullMeta && (
                  <Tabs.Content className="tab-content metadata-tab-content" value="metadata">
                    <pre className="resource-details-json">{JSON.stringify(fullMeta, null, 2)}</pre>
                  </Tabs.Content>
                )}
              </Tabs.Root>
            )}
          </DialogWindow>
        </RadixDialog.Content>
      </RadixDialog.Portal>
    </RadixDialog.Root>
  )
}

export default ResourceDetailsDialog
