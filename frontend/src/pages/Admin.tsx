import React, {useContext} from "react";
import {Navigate} from "react-router-dom";
import * as Tabs from "@radix-ui/react-tabs";
import {SessionContext} from "../api/Constants";
import {SidebarToggle} from "../components/navigation/AppShell";
import BucketsConfig from "../components/dialogs/BucketsConfig";
import './Admin.scss';

const Admin = () => {
  const session = useContext(SessionContext)

  if (!session.isAdmin())
    return <Navigate to="/" replace />

  return (
    <div className="admin-page">
      <div className="app-page-header">
        <SidebarToggle />
        <span className="admin-title">Admin</span>
      </div>
      <div className="admin-content">
        <Tabs.Root className="admin-tabs" defaultValue="buckets">
          <Tabs.List className="tabs-list">
            <Tabs.Trigger className="tab-trigger" value="buckets">Buckets</Tabs.Trigger>
          </Tabs.List>
          <Tabs.Content className="tab-content" value="buckets">
            <BucketsConfig />
          </Tabs.Content>
        </Tabs.Root>
      </div>
    </div>
  )
}

export default Admin
