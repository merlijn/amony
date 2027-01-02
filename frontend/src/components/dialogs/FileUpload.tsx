import React, { ChangeEvent, useRef, useState } from 'react';
import * as Tabs from '@radix-ui/react-tabs';
import { FiImage } from 'react-icons/fi';
import { ResourceDto, uploadResource } from '../../api/generated';
import { useAppConfig } from '../../api/ConfigContext';
import { thumbnailUrl } from '../../api/ResourceUrls';
import DialogWindow from '../common/DialogWindow';
import './FileUpload.scss';

const DEFAULT_BUCKET_ID = 'media';

type UploadStatus = 'pending' | 'uploading' | 'done' | 'error';

type UploadItem = {
  id: number;
  file: File;
  status: UploadStatus;
  progress: number;
  resource?: ResourceDto;
};

const statusText = (item: UploadItem): string => {
  switch (item.status) {
    case 'pending':
      return 'Pending';
    case 'uploading':
      return item.progress > 0 && item.progress < 100 ? `Uploading ${item.progress}%` : 'Uploading';
    case 'done':
      return 'Done';
    case 'error':
      return 'Failed';
  }
};

type FileUploadProps = {
  onClose?: () => void;
};

const FileUpload = ({ onClose }: FileUploadProps) => {
    const config = useAppConfig();
    const [items, setItems] = useState<Array<UploadItem>>([]);
    const nextId = useRef(0);

    const isUploading = items.some(item => item.status === 'uploading');
    const hasPending = items.some(item => item.status === 'pending' || item.status === 'error');

    const updateItem = (id: number, update: Partial<UploadItem>) => {
      setItems(prev => prev.map(item => (item.id === id ? { ...item, ...update } : item)));
    };

    const onFileChange = (event: ChangeEvent<HTMLInputElement>) => {
      const selected = Array.from(event.target.files ?? []);
      event.target.value = '';
      if (selected.length === 0) return;

      const newItems: Array<UploadItem> = selected.map(file => ({
        id: nextId.current++,
        file,
        status: 'pending',
        progress: 0,
      }));
      setItems(prev => [...prev, ...newItems]);
    };

    const onFileUpload = async () => {
      const queue = items.filter(item => item.status === 'pending' || item.status === 'error');
      if (queue.length === 0 || isUploading) return;

      for (const item of queue) {
        updateItem(item.id, { status: 'uploading', progress: 0 });

        try {
          const resource = await uploadResource(DEFAULT_BUCKET_ID, item.file, {
            headers: {
              'Content-Type': item.file.type || 'application/octet-stream',
              'X-Filename': encodeURIComponent(item.file.name),
            },
            onUploadProgress: (progressEvent) => {
              if (progressEvent.total) {
                const percentComplete = Math.round((progressEvent.loaded / progressEvent.total) * 100);
                updateItem(item.id, { progress: percentComplete });
              }
            },
          });
          updateItem(item.id, { status: 'done', progress: 100, resource });
        } catch {
          updateItem(item.id, { status: 'error', progress: 0 });
        }
      }
    };

    return (
      <DialogWindow>
        <div className="file-upload">
          <Tabs.Root className="file-upload-tabs" defaultValue="upload">
            <Tabs.List className="tabs-list">
              <Tabs.Trigger className="tab-trigger" value="upload">Upload</Tabs.Trigger>
            </Tabs.List>

            <Tabs.Content className="tab-content file-upload-tab-content" value="upload">
              <div className="file-upload-select-row">
                <input
                  type="file"
                  multiple
                  className="file-upload-input"
                  accept=".mp4,video/*,image/*"
                  onChange={onFileChange}
                  disabled={isUploading}
                />
                <button
                  type="button"
                  className="button-primary file-upload-upload-button"
                  onClick={onFileUpload}
                  disabled={!hasPending || isUploading}
                >
                  {isUploading ? 'Uploading...' : 'Upload'}
                </button>
              </div>

              <ul className="file-upload-list" aria-label="Selected files">
                {items.map(item => (
                  <li key={item.id} className="file-upload-item">
                    <span className="file-upload-thumbnail">
                      {item.resource ? (
                        <img
                          src={thumbnailUrl(item.resource, config, 54)}
                          alt=""
                          className="file-upload-thumbnail-img"
                        />
                      ) : (
                        <FiImage aria-hidden="true" />
                      )}
                    </span>
                    <span className="file-upload-item-title" title={item.resource?.title || item.file.name}>
                      {item.resource?.title || item.file.name}
                    </span>
                    <span className={`file-upload-item-status file-upload-item-status--${item.status}`}>
                      {statusText(item)}
                    </span>
                  </li>
                ))}
              </ul>
            </Tabs.Content>
          </Tabs.Root>

          <div className="file-upload-actions">
            <button
              type="button"
              className="button-secondary"
              onClick={onClose}
            >
              Done
            </button>
          </div>
        </div>
      </DialogWindow>
    );
  }

export default FileUpload;
