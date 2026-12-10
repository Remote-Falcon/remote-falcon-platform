import { IconButton, Link, Tooltip, Typography } from '@mui/material';
import { IconInfoCircle } from '@tabler/icons-react';
import PropTypes from 'prop-types';
import { Link as RouterLink } from 'react-router-dom';

import StatTile from '../../../../ui-component/StatTile';

// Issue #189: page views that arrived with utm_source=qr, which the QR Code
// page appends when "Tag with print campaign" is on. Counts come from
// dashboardStats.qrVisits for the selected range; `unique` is distinct viewers
// across the whole range (anonymous viewerId, falling back to IP).
//
// Zero state carries the setup help in an info tooltip (kept off the card so
// the hero row stays one line tall): nothing was recorded before this shipped,
// and untagged QR codes can't be told apart from any other visit.
const QrVisitsTile = ({ visits, delta }) => {
  const unique = visits?.unique || 0;
  const total = visits?.total || 0;

  if (total === 0) {
    return (
      <StatTile
        label="QR Code Visits"
        value={0}
        accent="text.secondary"
        subtle
        icon={
          <Tooltip
            arrow
            title={
              <span data-testid="qr-visits-empty">
                Turn on &ldquo;Tag with print campaign&rdquo; on the{' '}
                <Link component={RouterLink} to="/control-panel/qr-code" color="inherit" underline="always">
                  QR Code page
                </Link>{' '}
                and reprint your sign. Counting starts from this release, so earlier scans aren&rsquo;t included.
              </span>
            }
          >
            <IconButton size="small" aria-label="How QR code visits are counted" sx={{ color: 'inherit', mt: -0.5, mr: -0.5 }}>
              <IconInfoCircle size={18} stroke={1.75} />
            </IconButton>
          </Tooltip>
        }
      />
    );
  }

  return (
    <StatTile
      label="QR Code Visits"
      value={
        <>
          {unique}
          <Typography component="span" variant="body2" sx={{ ml: 1, color: 'text.secondary', fontWeight: 400 }}>
            {unique === 1 ? 'viewer' : 'viewers'} &middot; {total} {total === 1 ? 'hit' : 'hits'}
          </Typography>
        </>
      }
      accent="secondary.main"
      subtle
      delta={delta}
    />
  );
};

QrVisitsTile.propTypes = {
  visits: PropTypes.shape({
    unique: PropTypes.number,
    total: PropTypes.number
  }),
  delta: PropTypes.shape({
    text: PropTypes.node.isRequired,
    color: PropTypes.string
  })
};

export default QrVisitsTile;
