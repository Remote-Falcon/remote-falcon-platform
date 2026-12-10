import { useMemo } from 'react';

import { Box, Grid, Skeleton, Stack } from '@mui/material';
import PropTypes from 'prop-types';

import StatTile from '../../../../ui-component/StatTile';
import { useSelector } from '../../../../store';
import { ViewerControlMode } from '../../../../utils/enum';

import CalendarHeatmap from './CalendarHeatmap';
import HourlyHeatmap from './HourlyHeatmap';
import QrVisitsTile from './QrVisitsTile';
import RequestsPerNight from './RequestsPerNight';
import useAnalyticsFilters from './useAnalyticsFilters';
import useDashboardStats from './useDashboardStats';

// Helpers --------------------------------------------------------------

const sumDailyTotals = (days) => (days || []).reduce((acc, d) => acc + (d.total || 0), 0);
const sumDailyUniques = (days) => (days || []).reduce((acc, d) => acc + (d.unique || 0), 0);
const sumSeqTotals = (block) => (block?.sequences || []).reduce((acc, s) => acc + (s.total || 0), 0);

const formatPctDelta = (current, prior) => {
  if (!prior || prior === 0) {
    return current > 0 ? { sign: '+', text: 'new', color: 'success.main' } : null;
  }
  const pct = Math.round(((current - prior) / prior) * 100);
  if (pct === 0) return { sign: '', text: 'no change', color: 'text.secondary' };
  return {
    sign: pct > 0 ? '+' : '',
    text: `${pct > 0 ? '+' : ''}${pct}% vs prior`,
    color: pct > 0 ? 'success.main' : 'error.main'
  };
};

const HeroStatsRow = ({ current }) => {
  const { priorRange, compareToPrior } = useAnalyticsFilters();
  const { show } = useSelector((state) => state.show);
  const prior = useDashboardStats(compareToPrior ? priorRange : null);

  const isJukebox = show?.preferences?.viewerControlMode === ViewerControlMode.JUKEBOX;
  const interactionField = isJukebox ? 'jukeboxBySequence' : 'votingBySequence';

  const stats = useMemo(() => {
    const d = current.data;
    if (!d) return null;
    return {
      uniqueViewers: sumDailyUniques(d.page),
      totalViewers: sumDailyTotals(d.page),
      interactions: sumSeqTotals(d[interactionField]),
      activeNights: (d.page || []).filter((day) => (day.unique || 0) > 0).length,
      sparkUnique: (d.page || []).map((day) => day.unique || 0)
    };
  }, [current.data, interactionField]);

  const priorStats = useMemo(() => {
    if (!prior.data) return null;
    return {
      uniqueViewers: sumDailyUniques(prior.data.page),
      totalViewers: sumDailyTotals(prior.data.page),
      interactions: sumSeqTotals(prior.data[interactionField]),
      activeNights: (prior.data.page || []).filter((day) => (day.unique || 0) > 0).length
    };
  }, [prior.data, interactionField]);

  if (current.loading) {
    return (
      <Grid container spacing={2}>
        {[0, 1, 2, 3, 4].map((i) => (
          <Grid item xs={12} sm={6} md key={i}>
            <Skeleton variant="rectangular" height={120} sx={{ borderRadius: 1 }} />
          </Grid>
        ))}
      </Grid>
    );
  }

  if (!stats) return null;

  const interactionLabel = isJukebox ? 'Requests' : 'Votes';

  return (
    <Grid container spacing={2}>
      <Grid item xs={12} sm={6} md>
        <StatTile
          label="Unique viewers"
          value={stats.uniqueViewers}
          sparkValues={stats.sparkUnique}
          accent="primary.main"
          subtle
          delta={compareToPrior && priorStats ? formatPctDelta(stats.uniqueViewers, priorStats.uniqueViewers) : null}
        />
      </Grid>
      <Grid item xs={12} sm={6} md>
        <StatTile
          label="Total page hits"
          value={stats.totalViewers}
          sparkValues={(current.data.page || []).map((d) => d.total || 0)}
          accent="success.main"
          subtle
          delta={compareToPrior && priorStats ? formatPctDelta(stats.totalViewers, priorStats.totalViewers) : null}
        />
      </Grid>
      <Grid item xs={12} sm={6} md>
        <StatTile
          label={interactionLabel}
          value={stats.interactions}
          accent="warning.main"
          subtle
          delta={compareToPrior && priorStats ? formatPctDelta(stats.interactions, priorStats.interactions) : null}
        />
      </Grid>
      <Grid item xs={12} sm={6} md>
        <StatTile
          label="Active nights"
          value={stats.activeNights}
          accent="text.secondary"
          subtle
          delta={compareToPrior && priorStats ? formatPctDelta(stats.activeNights, priorStats.activeNights) : null}
        />
      </Grid>
      <Grid item xs={12} sm={6} md>
        <QrVisitsTile
          visits={current.data.qrVisits}
          delta={
            compareToPrior && prior.data
              ? formatPctDelta(current.data.qrVisits?.unique || 0, prior.data.qrVisits?.unique || 0)
              : null
          }
        />
      </Grid>
    </Grid>
  );
};


// Overview tab ---------------------------------------------------------

// V1 NarrativeSummary was removed at user request — its templated paragraph
// took up real estate without earning the read. The hero stats row now
// leads the page directly.
// One DASHBOARD_STATS fetch for the range, shared by every card below:
// the query's cost scales with the show's whole stats history, so each
// card fetching its own copy multiplied Mongo load on large shows.
const statsShape = PropTypes.shape({ data: PropTypes.object, loading: PropTypes.bool, error: PropTypes.object });

HeroStatsRow.propTypes = { current: statsShape.isRequired };

const OverviewTab = () => {
  const { range } = useAnalyticsFilters();
  const stats = useDashboardStats(range);
  return (
    <Stack spacing={2}>
      {/* Box wrapper: Stack zeroes its children's margins, which strips the
          Grid container's negative spacing offset and pushes the row 16px
          out of line with the cards below. */}
      <Box>
        <HeroStatsRow current={stats} />
      </Box>
      <RequestsPerNight stats={stats} />
      <CalendarHeatmap stats={stats} />
      <HourlyHeatmap />
    </Stack>
  );
};

export default OverviewTab;
