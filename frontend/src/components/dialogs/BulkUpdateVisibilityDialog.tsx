import React, {useEffect, useState} from "react"
import {BulkVisibilityUpdateDto, modifyResourceVisibilityBulk, ResourceDto} from "../../api/generated"
import * as RadixDialog from "@radix-ui/react-dialog"
import "../common/Dialog.scss"
import "./BulkUpdateVisibilityDialog.scss"
import DialogContainer from "../common/DialogWindow"
import Select from "../forms/Select"

type BulkUpdateVisibilityProps = {
  selectedResources: ResourceDto[]
  visible: boolean
  onUpdate: (visibility: string) => void
  onHide: () => void
}

const BulkUpdateVisibilityDialog = ({selectedResources, visible, onUpdate, onHide}: BulkUpdateVisibilityProps) => {
  const [isSubmitting, setIsSubmitting] = useState(false)
  const [error, setError] = useState<string | undefined>(undefined)
  const [visibility, setVisibility] = useState("public")

  useEffect(() => {
    if (visible) {
      setError(undefined)
      setVisibility(
        selectedResources.length > 0 && selectedResources.every(resource => resource.visibility === "private")
          ? "private"
          : "public"
      )
    } else {
      setIsSubmitting(false)
    }
  }, [visible, selectedResources])

  const handleBulkUpdate = () => {
    if (selectedResources.length === 0) {
      setError("Select at least one resource to update.")
      return
    }

    const payload: BulkVisibilityUpdateDto = {
      ids: selectedResources.map(resource => resource.resourceId),
      visibility
    }

    setIsSubmitting(true)
    setError(undefined)

    modifyResourceVisibilityBulk(selectedResources[0].bucketId, payload) // TODO Using the bucketId of the first resource is not proper
      .then(() => {
        onUpdate(visibility)
      })
      .catch(() => {
        setError("Failed to update visibility. Please try again.")
      })
      .finally(() => {
        setIsSubmitting(false)
      })
  }

  return (
    <RadixDialog.Root open={visible} onOpenChange={(open) => { if (!open) onHide() }}>
      <RadixDialog.Portal>
        <RadixDialog.Overlay className="dialog-overlay" />
        <RadixDialog.Content className="dialog-content">
          <DialogContainer>
            <div className="bulk-visibility-modal">
              <h2>Update visibility</h2>
              <p>{`Updating ${selectedResources.length} resource${selectedResources.length === 1 ? "" : "s"}.`}</p>

              <Select value={visibility} onChange={(e) => setVisibility(e.target.value)} disabled={isSubmitting}>
                <option value="private">private</option>
                <option value="public">public</option>
              </Select>

              {error && <div className="bulk-visibility-error">{error}</div>}

              <div className="bulk-visibility-actions">
                <button className="button-secondary" type="button" onClick={onHide} disabled={isSubmitting}>
                  Cancel
                </button>
                <button
                  className="button-primary"
                  type="button"
                  onClick={handleBulkUpdate}
                  disabled={isSubmitting}
                >
                  {isSubmitting ? "Saving..." : "Apply"}
                </button>
              </div>
            </div>
          </DialogContainer>
        </RadixDialog.Content>
      </RadixDialog.Portal>
    </RadixDialog.Root>
  )
}

export default BulkUpdateVisibilityDialog
