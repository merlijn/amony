import React, {useContext} from "react";
import {Navigate, Route, Routes, useLocation, useNavigate} from "react-router-dom";
import * as Tabs from "@radix-ui/react-tabs";
import {SessionContext} from "../api/Constants";
import BucketsConfig from "../components/dialogs/BucketsConfig";
import './Admin.scss';

const Admin = () => {
  const session = useContext(SessionContext)
  const location = useLocation()
  const navigate = useNavigate()

  if (!session.isAdmin())
    return <Navigate to="/" replace />

  return (
    <div className="admin-page">
      <div className="app-page-header">
        <span className="admin-title">Admin</span>
      </div>
      <div className="admin-content">
        <Tabs.Root className="admin-tabs" defaultValue="buckets">
          <Tabs.List className="tabs-list">
            <Tabs.Trigger
              className = "tab-trigger"
              value     = "buckets"
              onClick   = { () => { if (location.pathname !== "/admin/buckets") navigate("/admin/buckets") } }>
              Buckets
            </Tabs.Trigger>
          </Tabs.List>
          <Tabs.Content className="tab-content" value="buckets">
            <Routes>
              <Route index element={<Navigate to="/admin/buckets" replace />} />
              <Route path="buckets" element={<BucketsConfig view="list" />} />
              <Route path="buckets/create" element={<BucketsConfig view="create" />} />
              <Route path="buckets/edit" element={<BucketsConfig view="edit" />} />
              <Route path="buckets/actions" element={<BucketsConfig view="actions" />} />
              <Route path="*" element={<Navigate to="/admin/buckets" replace />} />
            </Routes>
          </Tabs.Content>
        </Tabs.Root>
      </div>
    </div>
  )
}

export default Admin
