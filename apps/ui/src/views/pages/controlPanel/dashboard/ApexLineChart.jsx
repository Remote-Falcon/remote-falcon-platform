import { useEffect, useState } from 'react';

import { useTheme } from '@mui/material/styles';
import moment from 'moment-timezone';
import PropTypes from 'prop-types';
import ReactApexChart from 'react-apexcharts';

import useConfig from '../../../../hooks/useConfig';

import { renderBreakdownTooltip } from './breakdownTooltip';

const lineChartOptions = {
  chart: {
    height: 350,
    type: 'line',
    zoom: {
      enabled: false
    },
    toolbar: {
      show: false
    }
  },
  dataLabels: {
    enabled: false
  },
  stroke: {
    curve: 'smooth'
  },
  xaxis: {
    type: 'datetime'
  }
};

const ApexLineChart = ({ timezone, ...otherProps }) => {
  const theme = useTheme();
  const { navType } = useConfig();

  const { primary } = theme.palette.text;
  const darkLight = theme.palette.dark.light;
  const grey200 = theme.palette.grey200;
  const secondary = theme.palette.secondary.main;

  const [options, setOptions] = useState(lineChartOptions);

  useEffect(() => {
    const tz = timezone || moment.tz.guess();
    const { seriesLabels, yValue } = otherProps.chartData || {};
    // With a per-point breakdown (chartData.seriesLabels[i] = [{ name, total }])
    // the tooltip is drawn by hand so the total sits above the rows.
    const custom = seriesLabels
      ? ({ series, seriesIndex, dataPointIndex, w }) =>
          renderBreakdownTooltip({
            heading: moment.tz(w.globals.seriesX[seriesIndex][dataPointIndex], tz).format('MMM DD, YYYY'),
            total: `${yValue}${Number(series[seriesIndex][dataPointIndex]).toLocaleString()}`,
            rows: seriesLabels[dataPointIndex]
          })
      : undefined;
    setOptions((prevState) => ({
      ...prevState,
      colors: [secondary],
      markers: {
        size: 5
      },
      xaxis: {
        axisTicks: {
          offsetX: 15
        },
        labels: {
          style: {
            colors: primary
          },
          formatter(value) {
            return moment.tz(value, tz).format('MMM DD');
          }
        }
      },
      yaxis: {
        labels: {
          style: {
            colors: primary
          }
        }
      },
      grid: {
        borderColor: grey200
      },
      tooltip: {
        followCursor: true,
        theme: navType === 'dark' ? 'dark' : 'light',
        x: {
          formatter(value) {
            return moment.tz(value, tz).format('MMM DD, YYYY');
          }
        },
        y: {
          formatter(value) {
            return `${yValue}${value}`;
          }
        },
        custom,
        marker: {
          show: false
        }
      }
    }));
  }, [darkLight, grey200, navType, otherProps.chartData, primary, secondary, timezone]);
  return (
    <div id="chart">
      <ReactApexChart options={options} series={[otherProps.chartData]} type="line" height={350} />
    </div>
  );
};

ApexLineChart.propTypes = {
  chartData: PropTypes.object,
  timezone: PropTypes.string
};

ApexLineChart.defaultProps = {
  chartData: {}
};

export default ApexLineChart;
