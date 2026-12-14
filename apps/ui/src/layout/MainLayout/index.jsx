import React, { useMemo } from 'react';

import { AppBar, Box, Container, CssBaseline, GlobalStyles, Toolbar, useMediaQuery } from '@mui/material';
import { alpha, useTheme } from '@mui/material/styles';
import { Outlet } from 'react-router-dom';

import useActivationMilestone from '../../hooks/useActivationMilestone';
import useConfig from '../../hooks/useConfig';
import useScrollToHash from '../../hooks/useScrollToHash';
import useSequencesMilestone from '../../hooks/useSequencesMilestone';
import { useDispatch, useSelector } from '../../store';
import { openDrawer } from '../../store/slices/menu';
import CommandPalette from '../../ui-component/CommandPalette';

import Header from './Header';
import ImpersonationBanner from './ImpersonationBanner';
import PlatformStatusBanner from './PlatformStatusBanner';
import Sidebar from './Sidebar';

// v2 layout: full-height sidebar (logo at top, footer at bottom) with the
// AppBar living inside the content column — not spanning the viewport.
// This matches the mockup's `.app` CSS grid (rail | content), where the
// topbar starts after the rail and only spans the content area.
const MainLayout = () => {
  const theme = useTheme();
  // Drawer is persistent (open) at md+ and switches to temporary
  // (closed, opened via the header hamburger) below md. Sidebar handles
  // auto-railing between md and lg internally.
  const matchDownMd = useMediaQuery(theme.breakpoints.down('md'));

  const dispatch = useDispatch();
  const { drawerOpen } = useSelector((state) => state.menu);
  const { container } = useConfig();

  // Command palette settings search lands on /page#setting-id.
  useScrollToHash();

  // PRD-013 P0-3 — fires activation_completed on the show's first go-live,
  // regardless of which surface flipped viewer control.
  useActivationMilestone();

  // PRD-013 P0-3 — fires sequences_imported once a show is observed with
  // songs on it, whichever path put them there (FPP sync is server-side
  // and leaves no client event of its own).
  useSequencesMilestone();

  React.useEffect(() => {
    dispatch(openDrawer(!matchDownMd));
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [matchDownMd]);

  // 56px topbar height comes from `theme.mixins.toolbar` in
  // themes/index.jsx. Toolbar is sticky inside the content column so it
  // stays visible as the user scrolls long pages.
  const header = useMemo(
    () => (
      <Toolbar>
        <Header />
      </Toolbar>
    ),
    []
  );

  return (
    <Box sx={{ minHeight: '100vh', display: 'flex', flexDirection: 'column' }}>
      <CssBaseline />

      {/* Admin impersonation warning. Renders nothing when not impersonating. */}
      <ImpersonationBanner />

      {/* RF-wide incident notice from status.remotefalcon.com. Renders nothing while all is up. */}
      <PlatformStatusBanner />

      <Box sx={{ display: 'flex', flex: 1, minHeight: 0 }}>
        <Sidebar />

        {/* Content column — owns its own AppBar, scrollable main area */}
        <Box
          sx={{
            flexGrow: 1,
            display: 'flex',
            flexDirection: 'column',
            minWidth: 0,
            bgcolor: theme.palette.background.default
          }}
        >
          <AppBar
            enableColorOnDark
            position="sticky"
            color="inherit"
            elevation={0}
            sx={{
              top: 0,
              bgcolor: theme.palette.background.default,
              // Dark mode: nearly-invisible hairline. Bright `palette.divider`
              // values create a "stitched panes" look that the v2 mockup
              // deliberately avoids. Light mode still gets a visible line
              // for separation against the lighter content bg.
              borderBottom: (t) =>
                t.palette.mode === 'dark'
                  ? '1px solid rgba(255,255,255,0.04)'
                  : `1px solid ${t.palette.divider}`
            }}
          >
            {header}
          </AppBar>

          <Box
            component="main"
            sx={{
              flex: 1,
              minWidth: 0,
              p: { xs: 2, md: 3 }
            }}
          >
            {container ? (
              <Container maxWidth="lg" disableGutters>
                <Outlet />
              </Container>
            ) : (
              <Outlet />
            )}
          </Box>
        </Box>
      </Box>

      <CommandPalette />
      {/* Settings the command palette jumps to (see useScrollToHash) */}
      <GlobalStyles
        styles={(t) => ({
          // Inset + tint: settings rows sit inside cards that clip an
          // outer outline, and a thin teal line alone is lost in dark mode.
          '[data-rf-highlight="true"]': {
            outline: `2px solid ${t.palette.primary.main}`,
            outlineOffset: -2,
            borderRadius: 4,
            backgroundColor: alpha(t.palette.primary.main, 0.16)
          }
        })}
      />
    </Box>
  );
};

export default MainLayout;
