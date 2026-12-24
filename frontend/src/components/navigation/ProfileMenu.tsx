import {useContext} from "react";
import * as DropdownMenu from "@radix-ui/react-dropdown-menu";
import {CgProfile} from "react-icons/cg";
import {authLogout} from "../../api/generated";
import {SessionContext} from "../../api/Constants";
import "./ProfileMenu.scss";

const ProfileMenu = () => {

  const session = useContext(SessionContext);

  const doLogout = async () => {
    // The backend clears the local session and, when the provider supports it, returns a URL that
    // ends the upstream identity provider session too.
    const {logoutUrl} = await authLogout();
    if (logoutUrl) window.location.href = logoutUrl;
    else window.location.reload();
  }

  return (
    <DropdownMenu.Root>
      <DropdownMenu.Trigger asChild>
        <button type="button" className="profile-menu-button" aria-label="Profile">
          <CgProfile />
        </button>
      </DropdownMenu.Trigger>
      <DropdownMenu.Portal>
        <DropdownMenu.Content className="profile-dropdown-content" align="end" sideOffset={4}>
          {session.email && <div className="profile-dropdown-email" title={session.email}>{session.email}</div>}
          <DropdownMenu.Item className="profile-dropdown-item" onSelect={() => { void doLogout(); }}>
            Logout
          </DropdownMenu.Item>
        </DropdownMenu.Content>
      </DropdownMenu.Portal>
    </DropdownMenu.Root>
  );
}

export default ProfileMenu
