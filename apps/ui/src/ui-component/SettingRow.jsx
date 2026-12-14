import PropTypes from 'prop-types';

import InfoTwoToneIcon from '@mui/icons-material/InfoTwoTone';
import { CardActions, Grid, IconButton, Stack, Typography } from '@mui/material';

// One labelled setting: title (+ optional docs link) and description on the
// left, the control on the right. The `id` is the anchor the command palette
// jumps to (see CommandPalette/settingsIndex.js), so keep it stable: for
// Remote Falcon Settings rows it matches the docs page's section slug.
const INDENT_ML = [undefined, 2, 4];

const SettingRow = ({ id, title, docsUrl, description, indent = 0, children, ...rest }) => (
  <CardActions id={id} {...rest}>
    <Grid container alignItems="center" justifyContent="space-between" spacing={2}>
      <Grid item xs={12} md={6} lg={4} ml={INDENT_ML[indent]}>
        <Stack direction="row" spacing={2} pb={1}>
          <Typography variant="h4">{title}</Typography>
          {docsUrl && (
            // A real button so keyboard and screen-reader users can open the
            // docs; zero padding keeps the icon where the bare SVG sat.
            <IconButton
              size="small"
              sx={{ p: 0, color: 'inherit' }}
              aria-label={typeof title === 'string' ? `${title} documentation` : 'Setting documentation'}
              data-testid={`setting-docs-${id}`}
              onClick={() => window.open(docsUrl, '_blank', 'noreferrer')}
            >
              <InfoTwoToneIcon fontSize="small" />
            </IconButton>
          )}
        </Stack>
        {description && (
          <Typography component="div" variant="caption">
            {description}
          </Typography>
        )}
      </Grid>
      <Grid item xs={12} md={6} lg={4}>
        {children}
      </Grid>
    </Grid>
  </CardActions>
);

SettingRow.propTypes = {
  id: PropTypes.string.isRequired,
  title: PropTypes.node.isRequired,
  docsUrl: PropTypes.string,
  description: PropTypes.node,
  indent: PropTypes.oneOf([0, 1, 2]),
  children: PropTypes.node
};

export default SettingRow;
