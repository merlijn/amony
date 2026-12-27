import React, {createContext, ReactNode, useContext} from "react";
import {Link, useLocation} from "react-router-dom";
import {MdAdminPanelSettings, MdExplore, MdMenu, MdPeople, MdPerson} from "react-icons/md";
import {SessionContext} from "../../api/Constants";
import {resourceListMode} from "../../api/Util";
import {usePrefs} from "../../api/Prefs";
import './AppShell.scss';

type ShellContextValue = {
  sidebarOpen: boolean
  toggleSidebar: () => void
}

const ShellContext = createContext<ShellContextValue>({sidebarOpen: false, toggleSidebar: () => {}})

export const SidebarToggle = (props: { className?: string }) => {
  const { sidebarOpen, toggleSidebar } = useContext(ShellContext)

  return (
    <button
      type      = "button"
      className = {`sidebar-toggle ${props.className ?? ""}`}
      aria-label = {sidebarOpen ? "Close menu" : "Open menu"}
      aria-expanded = {sidebarOpen}
      onClick   = { (e) => { e.currentTarget.blur(); toggleSidebar() } }>
      <MdMenu />
    </button>
  )
}

const SideBar = (props: { open: boolean }) => {
  const location = useLocation()
  const session = useContext(SessionContext)
  const onAdminPage = location.pathname.startsWith("/admin")
  const mode = resourceListMode(new URLSearchParams(location.search), session)

  return (
    <aside className={`app-sidebar ${props.open ? "open" : ""}`} inert={!props.open}>
      <nav className="app-sidebar-nav">
        <Link
          to        = "/search"
          className = {`app-sidebar-entry ${!onAdminPage && mode === "discover" ? "active" : ""}`}
          onClick   = { (e) => e.currentTarget.blur() }>
          <MdExplore />
          <span>Explore</span>
        </Link>
        {
          session.isLoggedIn() &&
            <Link
              to        = {`/search?user_id=${session.userId}`}
              className = {`app-sidebar-entry ${mode === "my-resources" ? "active" : ""}`}
              onClick   = { (e) => e.currentTarget.blur() }>
              <MdPerson />
              <span>My resources</span>
            </Link>
        }
        {
          session.isAdmin() &&
            <Link
              to        = "/search?manage=true"
              className = {`app-sidebar-entry ${mode === "manage-resources" ? "active" : ""}`}
              onClick   = { (e) => e.currentTarget.blur() }>
              <MdPeople />
              <span>Manage resources</span>
            </Link>
        }
        {
          session.isAdmin() &&
            <Link
              to        = "/admin/buckets"
              className = {`app-sidebar-entry ${onAdminPage ? "active" : ""}`}
              onClick   = { (e) => e.currentTarget.blur() }>
              <MdAdminPanelSettings />
              <span>Admin</span>
            </Link>
        }
      </nav>
    </aside>
  )
}

const AppShell = (props: { children: ReactNode }) => {
  const [prefs, updatePrefs] = usePrefs()
  const sidebarOpen = prefs.showSidebar

  const toggleSidebar = () => updatePrefs({showSidebar: !sidebarOpen})

  return (
    <ShellContext.Provider value={{sidebarOpen, toggleSidebar}}>
      <div className="app-shell">
        <SidebarToggle className="app-sidebar-toggle" />
        <SideBar open={sidebarOpen} />
        <div className="app-shell-content">
          {props.children}
        </div>
      </div>
    </ShellContext.Provider>
  )
}

export default AppShell
