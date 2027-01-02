import {BrowserRouter, Outlet, Route, Routes, useParams} from 'react-router-dom';
import React, {lazy, Suspense, useMemo, use} from 'react';
import {Constants, SessionContext} from "./api/Constants";
import {ConfigContext, AppConfig, defaultAppConfig} from "./api/ConfigContext";
import {pickSupportedImageFormat, pickSupportedVideoFormat} from "./api/MediaFormat";
import {getConfig, getSession} from "./api/generated";
import {AxiosError} from "axios";
import {SessionInfo} from "./api/Model";
import {ThemeProvider} from "./ThemeContext";
import {EventBusProvider} from "./components/common/EventBus";
import LoginPage from "./pages/LoginPage";
import AppShell from "./components/navigation/AppShell";

const Admin = lazy(() => import('./pages/Admin'));
const Compilation = lazy(() => import('./pages/Compilation'));
const Main = lazy(() => import('./pages/Main'));
const VideoWall = lazy(() => import('./pages/VideoWall'));

function App() {
  const sessionPromise = useMemo(() =>
      getSession()
        .then((sessionResponse) => ({
          userId: sessionResponse.userId ?? null,
          displayName: sessionResponse.displayName ?? null,
          email: sessionResponse.email ?? null,
          roles: sessionResponse.roles,
          isLoggedIn: () => sessionResponse.roles.includes("authenticated"),
          isAdmin: () => sessionResponse.roles.includes("admin")
        } as SessionInfo))
        .catch((error: AxiosError) => {
          if (error.response?.status === 401) {
            // Login is required and the user is not authenticated.
            return null;
          }
          console.log("Error getting session", error);
          return Constants.anonymousSession;
        }),
    []);

  const configPromise = useMemo(() =>
      getConfig()
        .then(async (config): Promise<AppConfig> => ({
          ...config,
          // The most preferred formats this browser can actually decode/play; resolved once at startup.
          imageFormat: await pickSupportedImageFormat(config.supportedImageFormats),
          videoFormat: pickSupportedVideoFormat(config.supportedVideoFormats),
        }))
        .catch((error: AxiosError) => {
          // Without config the frontend still works, it just falls back to the default thumbnail resolution and format.
          console.log("Error getting app config", error);
          return defaultAppConfig;
        }),
    []);

  return (
    <ThemeProvider>
      <div className="app-root">
        <BrowserRouter>
          <Suspense fallback={<div />}>
            <EventBusProvider>
              <SessionGate sessionPromise={sessionPromise} configPromise={configPromise} />
            </EventBusProvider>
          </Suspense>
        </BrowserRouter>
      </div>
    </ThemeProvider>
  );
}

function AppShellLayout() {
  return (
    <AppShell>
      <Outlet />
    </AppShell>
  )
}

function SessionGate({ sessionPromise, configPromise }: {
  sessionPromise: Promise<SessionInfo | null>,
  configPromise: Promise<AppConfig>
}) {
  const session = use(sessionPromise);
  const config  = use(configPromise);

  if (session === null) {
    return <LoginPage />;
  }

  return (
    <ConfigContext.Provider value={config}>
      <SessionContext.Provider value={session}>
        <Routes>
          <Route element={<AppShellLayout />}>
            <Route path="/" element={<Main />} />
            <Route path="/search" element={<Main />} />
            <Route path="/admin/*" element={<Admin />} />
          </Route>
          <Route path="/video-wall" element={<VideoWall />} />
          <Route path="/compilation" element={<Compilation />} />
        </Routes>
      </SessionContext.Provider>
    </ConfigContext.Provider>
  );
}

export default App;
